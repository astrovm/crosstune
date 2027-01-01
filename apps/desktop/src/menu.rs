//! macOS's menu bar, and the keys that hide, quit, minimize and close an app there. The other systems do it all by themselves.

use crate::texts::Language;
use gpui_kit::{App, KeyBinding, Menu, MenuItem, Window, actions};

actions!(crosstune, [Hide, Quit, Minimize, Close]);

/// Does what's picked in the menu, by its keys too. It comes before [`show`], as the menu says the keys there are.
pub fn listen(cx: &mut App) {
    cx.bind_keys([
        KeyBinding::new("cmd-h", Hide, None),
        KeyBinding::new("cmd-q", Quit, None),
        KeyBinding::new("cmd-m", Minimize, None),
        KeyBinding::new("cmd-w", Close, None),
    ]);
    cx.on_action(|_: &Hide, cx| cx.hide());
    cx.on_action(|_: &Quit, cx| cx.quit());
    cx.on_action(|_: &Minimize, cx| to_the_window(cx, |window| window.minimize_window()));
    cx.on_action(|_: &Close, cx| to_the_window(cx, Window::remove_window));
}

/// Does it to the window in use, once that's done with the key.
fn to_the_window(cx: &mut App, act: fn(&mut Window)) {
    cx.defer(move |cx| {
        cx.active_window().and_then(|window| window.update(cx, |_, window, _| act(window)).ok());
    });
}

/// Puts the menu there is in this language.
pub fn show(language: Language, cx: &App) {
    let [hide, quit, window, minimize, close] = words(language);
    cx.set_menus([
        Menu::new("Crosstune").items([MenuItem::action(hide, Hide), MenuItem::separator(), MenuItem::action(quit, Quit)]),
        Menu::new(window).items([MenuItem::action(minimize, Minimize), MenuItem::action(close, Close)]),
    ]);
}

/// Hide Crosstune, Quit Crosstune, Window, Minimize and Close, as macOS says them. Android has no such texts to take them from.
fn words(language: Language) -> [&'static str; 5] {
    match language.tag() {
        "de" => ["Crosstune ausblenden", "Crosstune beenden", "Fenster", "Im Dock ablegen", "Schließen"],
        "es" => ["Ocultar Crosstune", "Salir de Crosstune", "Ventana", "Minimizar", "Cerrar"],
        "fr" => ["Masquer Crosstune", "Quitter Crosstune", "Fenêtre", "Minimiser", "Fermer"],
        "hi" => ["Crosstune छिपाएँ", "Crosstune बंद करें", "विंडो", "मिनिमाइज़ करें", "बंद करें"],
        "id" => ["Sembunyikan Crosstune", "Tutup Crosstune", "Jendela", "Minikan", "Tutup"],
        "it" => ["Nascondi Crosstune", "Esci da Crosstune", "Finestra", "Contrai", "Chiudi"],
        "ja" => ["Crosstuneを非表示", "Crosstuneを終了", "ウインドウ", "しまう", "閉じる"],
        "ko" => ["Crosstune 가리기", "Crosstune 종료", "윈도우", "최소화", "닫기"],
        "nl" => ["Verberg Crosstune", "Stop Crosstune", "Venster", "Minimaliseer", "Sluit"],
        "pl" => ["Ukryj Crosstune", "Zakończ Crosstune", "Okno", "Minimalizuj okno", "Zamknij"],
        "pt" => ["Ocultar Crosstune", "Sair de Crosstune", "Janela", "Minimizar", "Fechar"],
        "ru" => ["Скрыть Crosstune", "Завершить Crosstune", "Окно", "Убрать в\u{a0}Dock", "Закрыть"],
        "tr" => ["Gizle: Crosstune", "Çık: Crosstune", "Pencere", "Simge Durumuna Küçült", "Kapat"],
        "zh-CN" => ["隐藏Crosstune", "退出Crosstune", "窗口", "最小化", "关闭"],
        "zh-TW" => ["隱藏Crosstune", "結束Crosstune", "視窗", "縮到最小", "關閉"],
        _ => ["Hide Crosstune", "Quit Crosstune", "Window", "Minimize", "Close"],
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use gpui_kit::{AnyWindowHandle, AppContext, Empty, TestAppContext};
    use std::collections::HashSet;
    use std::prelude::v1::test;

    fn window(cx: &mut TestAppContext) -> AnyWindowHandle {
        cx.update(listen);
        let window = cx.add_window(|_, _| Empty).into();
        // As the one in use.
        cx.update_window(window, |_, window, _| window.activate_window()).unwrap_or_else(|error| panic!("{error}"));
        cx.run_until_parked();
        window
    }

    #[test]
    fn every_language_has_a_menu_of_its_own() {
        let own: HashSet<_> = Language::all().map(words).collect();
        assert_eq!(own.len(), Language::all().count());
        assert_eq!(words(Language::closest(["en"])), ["Hide Crosstune", "Quit Crosstune", "Window", "Minimize", "Close"]);
    }

    #[gpui_kit::test]
    fn the_keys_of_a_mac_close_the_window(cx: &mut TestAppContext) {
        let window = window(cx);
        // Nothing in the pretend system says that it was asked to quit, and that closes no window by itself.
        cx.simulate_keystrokes(window, "cmd-q");
        assert_eq!(cx.windows().len(), 1);
        cx.simulate_keystrokes(window, "cmd-w");
        assert!(cx.windows().is_empty());
        // With no window left there's nothing to close.
        cx.update(|cx| cx.dispatch_action(&Close));
    }

    // What the pretend system says when it's asked for these.
    #[gpui_kit::test]
    #[should_panic(expected = "not implemented")]
    fn the_keys_of_a_mac_hide_the_app(cx: &mut TestAppContext) {
        let window = window(cx);
        cx.simulate_keystrokes(window, "cmd-h");
    }

    #[gpui_kit::test]
    #[should_panic(expected = "not implemented")]
    fn the_keys_of_a_mac_minimize_the_window(cx: &mut TestAppContext) {
        let window = window(cx);
        cx.simulate_keystrokes(window, "cmd-m");
    }
}
