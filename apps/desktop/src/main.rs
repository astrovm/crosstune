// The release opens no console on Windows.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod app;
mod computer;
mod finder;
mod icons;
mod look;
mod menu;
mod one;
#[cfg(test)]
mod phrases;
mod picture;
mod playing;
#[cfg(test)]
mod pretend;
mod settings;
mod texts;
mod updates;
mod web;

use app::{Crosstune, Tools};
use computer::ThisComputer;
use crosstune_core::shelf::FileShelf;
use directories::ProjectDirs;
use finder::{country, finder};
use futures_util::future::ready;
use futures_util::{StreamExt, TryStreamExt, stream};
use gpui_kit::component::TitleBar;
use gpui_kit::*;
use one::{link_in, or_hand_over};
use std::path::PathBuf;
use std::sync::Arc;
use web::Web;

/// Where the app keeps its files, by the system's own rules.
fn folder() -> Option<PathBuf> {
    ProjectDirs::from("cc", "", "Crosstune").map(|dirs| dirs.data_dir().to_path_buf())
}

/// The window it opens in.
fn window(cx: &App) -> WindowOptions {
    WindowOptions {
        window_bounds: Some(WindowBounds::centered(None, size(px(440.), px(760.)), cx)),
        window_min_size: Some(size(px(340.), px(420.))),
        app_id: Some("cc.crosstune.Crosstune".to_string()),
        titlebar: Some(TitlebarOptions { title: Some("Crosstune".into()), ..TitleBar::title_bar_options() }),
        // The app draws its own title bar, on Linux too.
        window_decorations: Some(WindowDecorations::Client),
        ..TitleBar::window_options()
    }
}

fn main() {
    // Anywhere else, other people who use the computer could read or change what it keeps.
    let Some(folder) = folder() else {
        eprintln!("there's no home folder to keep anything in");
        std::process::exit(1)
    };
    let link = std::env::args_os().nth(1).map(|asked| link_in(&asked.to_string_lossy())).unwrap_or_default();
    let Some(handed) = or_hand_over(&folder, &link) else { return };
    let web = Arc::new(Web::new());
    let locales: Vec<String> = sys_locale::get_locales().collect();
    let tools = Tools {
        finder: Arc::new(finder(web.clone(), &folder, &country(locales.iter().cloned()))),
        settings: Arc::new(FileShelf::new(&folder, "settings.json")),
        outside: web.clone(),
        updates: Arc::new(FileShelf::new(&folder, "updates.json")),
        folder,
        computer: Arc::new(ThisComputer::default()),
        locales,
    };
    let app = gpui_kit::application().with_assets(icons::Icons).with_http_client(web).with_quit_mode(QuitMode::LastWindowClosed);
    let (tell, asked) = smol::channel::unbounded();
    // As macOS hands links over.
    app.on_open_urls(move |urls| {
        for url in urls {
            let _ = tell.try_send(link_in(&url));
        }
    });
    app.run(move |cx| {
        gpui_kit::init(cx);
        if cfg!(target_os = "macos") {
            menu::listen(cx);
        }
        let opened = gpui_kit::open_window(window(cx), cx, |window, cx| cx.new(|cx| Crosstune::new(tools, window, cx)));
        cx.spawn(async move |cx| {
            let (window, app) = opened.await.unwrap_or_else(|error| {
                // With no window, nothing shows that it runs, and nothing closes it.
                eprintln!("the window can't be opened: {error:#}");
                std::process::exit(1)
            });
            app.update(cx, |app, cx| app.find(&link, true, cx));
            let links = stream::select(handed, asked).map(|link| {
                window.update(cx, |_, window, cx| {
                    window.activate_window();
                    app.update(cx, |app, cx| app.find(&link, true, cx));
                })
            });
            // Until the window closes.
            links.try_for_each(|()| ready(Ok(()))).await
        })
        .detach_and_log_err(cx);
    });
}

#[cfg(test)]
mod tests {
    use gpui_kit::{TestAppContext, WindowDecorations, px, size};

    #[gpui_kit::test]
    fn the_window_is_one_the_system_knows_as_the_app(cx: &mut TestAppContext) {
        let window = cx.update(|cx| super::window(cx));
        // Linux finds the app's name and icon by it.
        let entry = include_str!("../package/linux/cc.crosstune.Crosstune.desktop");
        let known_as = entry.lines().find_map(|line| line.strip_prefix("StartupWMClass="));
        assert!(known_as.is_some() && window.app_id.as_deref() == known_as);
        let bar = window.titlebar.unwrap_or_default();
        assert_eq!((bar.title.as_deref(), bar.appears_transparent), (Some("Crosstune"), true));
        assert_eq!(window.window_decorations, Some(WindowDecorations::Client));
        // As narrow as a phone, and never so small that nothing fits.
        let opens = window.window_bounds.map(|bounds| bounds.get_bounds().size);
        assert_eq!((opens, window.window_min_size), (Some(size(px(440.), px(760.))), Some(size(px(340.), px(420.)))));
    }

    #[test]
    fn the_app_keeps_its_files_in_a_folder_of_its_own() {
        let folder = super::folder();
        let is_its_own = folder.is_some_and(|at| at.is_absolute() && at.to_string_lossy().to_lowercase().contains("crosstune"));
        assert!(is_its_own);
    }
}
