//! A line of words drawn in parts, each under its reading, in as many rows as it takes. It's one element: a song has over a thousand parts,
//! and laid out each on its own they'd take too long for the words to glide.

use crosstune_core::readings::Ruby;
use gpui_kit::*;
use std::ops::Range;
use std::rc::Rc;

/// A line's parts, those of each unit on one row.
pub(super) type Units = Rc<[Vec<Ruby>]>;

/// How large readings are next to the words they're over.
const READINGS: f32 = 0.5;
/// How high a row of readings is next to its letters.
const ROW: f32 = 1.2;

pub(super) struct ReadOver {
    pub(super) units: Units,
    /// What's still to be sung of the line, by its bytes.
    pub(super) left: Option<Range<usize>>,
    /// The color of that, and of the readings.
    pub(super) dim: Hsla,
}

/// All that says how much room a line takes.
#[derive(Clone, PartialEq)]
pub(super) struct Look {
    units: Units,
    font: Font,
    letters: Pixels,
    row: Pixels,
    scale: f32,
}

struct Part {
    text: ShapedLine,
    reading: Option<ShapedLine>,
}

/// A text where it goes in the line, and how high its row is.
struct Placed {
    text: ShapedLine,
    at: Point<Pixels>,
    row: Pixels,
}

/// How many bytes of each part have been sung: all of them when nothing is `left`.
fn sung(units: &[Vec<Ruby>], left: Option<&Range<usize>>) -> Vec<Vec<usize>> {
    let mut ahead = left.map_or(usize::MAX, |left| left.start);
    let mut of = |part: &Ruby| {
        let sung = ahead.min(part.text.len());
        ahead -= sung;
        sung
    };
    units.iter().map(|unit| unit.iter().map(&mut of).collect()).collect()
}

/// What goes on each row, by how wide each is, when a row holds as much as `most`.
fn rows(widths: &[Pixels], most: Pixels) -> Vec<Range<usize>> {
    let mut rows: Vec<Range<usize>> = Vec::new();
    let mut taken = px(0.);
    for (at, &width) in widths.iter().enumerate() {
        match rows.last_mut().filter(|_| taken + width <= most) {
            Some(row) => {
                row.end = at + 1;
                taken += width;
            }
            None => {
                rows.push(at..at + 1);
                taken = width;
            }
        }
    }
    rows
}

impl Part {
    fn width(&self) -> Pixels {
        self.reading.iter().map(|reading| reading.width()).fold(self.text.width(), Pixels::max)
    }
}

fn wide<'p>(parts: impl IntoIterator<Item = &'p Part>) -> Pixels {
    parts.into_iter().map(Part::width).sum()
}

impl Look {
    fn of(units: &Units, window: &Window) -> Self {
        let style = window.text_style();
        let letters = style.font_size.to_pixels(window.rem_size());
        let row = window.pixel_snap(style.line_height.to_pixels(letters.into(), window.rem_size()));
        Self { units: units.clone(), font: style.font(), letters, row, scale: window.scale_factor() }
    }

    /// A unit, `scale` as large as the line is, with so many bytes `sung` of each part.
    fn shaped(&self, unit: &[Ruby], sung: &[usize], scale: f32, dim: Hsla, window: &Window) -> Vec<Part> {
        let own = window.text_style().color;
        let shape = |text: &str, size: Pixels, weight: FontWeight, runs: [(usize, Hsla); 2]| {
            let run = |(len, color)| TextRun { len, color, font: Font { weight, ..self.font.clone() }, ..TextRun::default() };
            window.text_system().shape_line(text.to_string().into(), size * scale, &runs.map(run), None)
        };
        let part = |(part, &sung): (&Ruby, &usize)| {
            let text = shape(&part.text, self.letters, self.font.weight, [(sung, own), (part.text.len() - sung, dim)]);
            let reading = |text: &String| shape(text, self.letters * READINGS, FontWeight::NORMAL, [(0, own), (text.len(), dim)]);
            Part { text, reading: part.reading.as_ref().map(reading) }
        };
        unit.iter().zip(sung).map(part).collect()
    }

    /// Each text in rows of `most`, and how much room they take. A unit wider than a row is as small as it takes to fit.
    fn laid(&self, line: &ReadOver, most: Pixels, window: &Window) -> (Vec<Placed>, Size<Pixels>) {
        let unit = |(unit, sung): (&Vec<Ruby>, Vec<usize>)| {
            let parts = self.shaped(unit, &sung, 1., line.dim, window);
            let width = wide(&parts);
            if width > most { self.shaped(unit, &sung, most / width, line.dim, window) } else { parts }
        };
        let units: Vec<Vec<Part>> = self.units.iter().zip(sung(&self.units, line.left.as_ref())).map(unit).collect();
        let over = window.pixel_snap(self.letters * READINGS * ROW);
        let (mut texts, mut size) = (Vec::new(), Size::default());
        for row in rows(&units.iter().map(wide).collect::<Vec<_>>(), most) {
            let parts = || units[row.clone()].iter().flatten();
            let top = if parts().any(|part| part.reading.is_some()) { size.height + over } else { size.height };
            let mut start = px(0.);
            for part in parts() {
                let width = part.width();
                let middle = |text: &ShapedLine| start + (width - text.width()) / 2.;
                let reading =
                    part.reading.iter().map(|text| Placed { text: text.clone(), at: point(middle(text), size.height), row: over });
                texts.extend(reading);
                texts.push(Placed { text: part.text.clone(), at: point(middle(&part.text), top), row: self.row });
                start += width;
            }
            size = Size { width: size.width.max(start.ceil()), height: top + self.row };
        }
        (texts, size)
    }
}

impl Element for ReadOver {
    type RequestLayoutState = Look;
    type PrepaintState = ();

    fn id(&self) -> Option<ElementId> {
        None
    }

    fn source_location(&self) -> Option<&'static std::panic::Location<'static>> {
        None
    }

    fn request_layout(
        &mut self,
        _: Option<&GlobalElementId>,
        _: Option<&InspectorElementId>,
        window: &mut Window,
        _: &mut App,
    ) -> (LayoutId, Look) {
        let look = Look::of(&self.units, window);
        let (laid, line) = (look.clone(), Self { units: self.units.clone(), left: None, dim: self.dim });
        let id = window.request_keyed_measured_layout(Style::default(), look.clone(), move |known, room, window, _| {
            let room = if let AvailableSpace::Definite(width) = room.width { width } else { Pixels::MAX };
            laid.laid(&line, known.width.unwrap_or(room), window).1
        });
        (id, look)
    }

    fn prepaint(
        &mut self,
        _: Option<&GlobalElementId>,
        _: Option<&InspectorElementId>,
        _: Bounds<Pixels>,
        _: &mut Look,
        _: &mut Window,
        _: &mut App,
    ) {
    }

    fn paint(
        &mut self,
        _: Option<&GlobalElementId>,
        _: Option<&InspectorElementId>,
        bounds: Bounds<Pixels>,
        look: &mut Look,
        (): &mut (),
        window: &mut Window,
        cx: &mut App,
    ) {
        // Most of a song is above or below what's seen of it.
        if !window.content_mask().bounds.intersects(&bounds) {
            return;
        }
        for Placed { text, at, row } in look.laid(self, bounds.size.width, window).0 {
            let _ = text.paint(bounds.origin + at, row, TextAlign::Left, None, window, cx);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::borrow::Cow;
    use std::cell::RefCell;
    use std::prelude::v1::test;
    use std::sync::Arc;

    /// "「 明日:あす" as a unit, its parts with a space between them.
    fn unit(parts: &str) -> Vec<Ruby> {
        let part = |part: &str| match part.split_once(':') {
            Some((text, reading)) => Ruby { text: text.to_string(), reading: Some(reading.to_string()) },
            None => Ruby { text: part.to_string(), reading: None },
        };
        parts.split(' ').map(part).collect()
    }

    #[test]
    fn a_line_is_sung_up_to_where_the_song_is() {
        let units = [unit("明日:あす"), unit("「 君:きみ")];
        let sung = |from: usize| sung(&units, Some(&(from..12)));
        assert_eq!([0, 3, 9].map(sung), [[vec![0], vec![0, 0]], [vec![3], vec![0, 0]], [vec![6], vec![3, 0]]]);
        assert_eq!(super::sung(&units, None), [vec![6], vec![3, 3]]);
    }

    #[test]
    fn those_that_dont_fit_go_on_the_next_row() {
        let rows = |widths: &[f32]| rows(&widths.iter().map(|&width| px(width)).collect::<Vec<_>>(), px(70.));
        assert_eq!(rows(&[40., 30., 30., 41., 100., 10.]), [0..2, 2..3, 3..4, 4..5, 5..6]);
        assert_eq!(rows(&[30., 30., 10., 1.]), [0..3, 3..4]);
        assert!(rows(&[]).is_empty());
    }

    #[gpui_kit::test]
    fn each_reading_is_over_the_middle_of_its_word(cx: &mut TestAppContext) {
        let units = ["君:きみのこと", "が", "「 明日:あす", "は"].map(unit).into_iter().collect();
        let line = ReadOver { units, left: None, dim: red() };
        cx.add_empty_window().update(|window, _| {
            let look = Look { letters: px(20.), row: px(27.), ..Look::of(&line.units, window) };
            let seen = |most: Pixels| {
                let (texts, size) = look.laid(&line, most, window);
                let text = |placed: &Placed| {
                    let middle = placed.at.x + placed.text.width() / 2.;
                    (placed.text.text.to_string(), [middle, placed.at.y, placed.row].map(|size| size.as_f32().round()))
                };
                (texts.iter().map(text).collect::<Vec<_>>(), [size.width, size.height].map(|side| side.as_f32()))
            };
            let all = |places: [[f32; 3]; 7]| {
                let texts = ["きみのこと", "君", "が", "「", "あす", "明日", "は"].map(str::to_string);
                texts.into_iter().zip(places).collect::<Vec<_>>()
            };
            // Here a letter is three fifths as wide as it's high, and half that in a reading, so きみのこと takes more room than 君.
            let one_row =
                [[15., 0., 12.], [15., 12., 27.], [36., 12., 27.], [48., 12., 27.], [66., 0., 12.], [66., 12., 27.], [84., 12., 27.]];
            assert_eq!(seen(Pixels::MAX), (all(one_row), [90., 39.]));
            let two_rows =
                [[15., 0., 12.], [15., 12., 27.], [36., 12., 27.], [6., 51., 27.], [24., 39., 12.], [24., 51., 27.], [42., 51., 27.]];
            assert_eq!(seen(px(70.)), (all(two_rows), [48., 78.]));
            // 「明日 is as small as it takes to stay on one row.
            let smaller =
                [[15., 0., 12.], [15., 12., 27.], [6., 39., 27.], [5., 78., 27.], [20., 66., 12.], [20., 78., 27.], [6., 105., 27.]];
            assert_eq!(seen(px(30.)), (all(smaller), [30., 132.]));
        });
    }

    /// A letter's picture is as wide as its size, and as high as a hundredth of its weight.
    struct Letters;

    impl PlatformTextSystem for Letters {
        fn add_fonts(&self, _: Vec<Cow<'static, [u8]>>) -> Result<()> {
            Ok(())
        }

        fn all_font_names(&self) -> Vec<String> {
            Vec::new()
        }

        fn font_id(&self, font: &Font) -> Result<FontId> {
            Ok(FontId(if font.weight == FontWeight::BOLD { 7 } else { 4 }))
        }

        fn font_metrics(&self, font: FontId) -> FontMetrics {
            NoopTextSystem.font_metrics(font)
        }

        fn typographic_bounds(&self, font: FontId, letter: GlyphId) -> Result<Bounds<f32>> {
            NoopTextSystem.typographic_bounds(font, letter)
        }

        fn advance(&self, font: FontId, letter: GlyphId) -> Result<Size<f32>> {
            NoopTextSystem.advance(font, letter)
        }

        fn glyph_for_char(&self, font: FontId, letter: char) -> Option<GlyphId> {
            NoopTextSystem.glyph_for_char(font, letter)
        }

        fn glyph_raster_bounds(&self, letter: &RenderGlyphParams) -> Result<Bounds<DevicePixels>> {
            let size = Size { width: letter.font_size.as_f32() as i32, height: letter.font_id.0 as i32 };
            Ok(Bounds { origin: Point::default(), size: size.map(DevicePixels) })
        }

        fn rasterize_glyph(&self, _: &RenderGlyphParams, bounds: Bounds<DevicePixels>) -> Result<(Size<DevicePixels>, Vec<u8>)> {
            Ok((bounds.size, Vec::new()))
        }

        fn layout_line(&self, text: &str, size: Pixels, runs: &[FontRun]) -> LineLayout {
            assert_eq!(runs.iter().map(|run| run.len).sum::<usize>(), text.len(), "{text}");
            let mut line = NoopTextSystem.layout_line(text, size, runs);
            for (run, font) in line.runs.iter_mut().zip(runs) {
                run.font_id = font.font_id;
            }
            line
        }

        fn recommended_rendering_mode(&self, _: FontId, _: Pixels) -> TextRenderingMode {
            TextRenderingMode::Grayscale
        }
    }

    #[test]
    fn a_line_has_no_name_nor_place_of_its_own() {
        let line = ReadOver { units: Rc::new([]), left: None, dim: red() };
        assert_eq!((line.id(), line.source_location()), (None, None));
    }

    /// Where a letter was painted, how large, and its color.
    type Painted = ([f32; 4], Hsla);

    #[derive(Clone, Default)]
    struct Paper(Rc<RefCell<Vec<Painted>>>);

    impl PlatformHeadlessRenderer for Paper {
        fn render_scene_to_image(&mut self, scene: &Scene, _: Size<DevicePixels>) -> Result<image::RgbaImage> {
            let painted = |letter: &MonochromeSprite| {
                let Bounds { origin, size } = letter.bounds;
                ([origin.x, origin.y, size.width, size.height].map(|side| side.as_f32()), letter.color)
            };
            *self.0.borrow_mut() = scene.monochrome_sprites.iter().map(painted).collect();
            Ok(image::RgbaImage::default())
        }

        fn render_scene(&mut self, _: &Scene, _: Size<DevicePixels>) -> Result<()> {
            Ok(())
        }

        fn sprite_atlas(&self) -> Arc<dyn PlatformAtlas> {
            Arc::new(HeadlessAtlas::default())
        }
    }

    /// A line, as wide as its words, and the same below what's seen of the page.
    struct Page(Units);

    impl Render for Page {
        fn render(&mut self, _: &mut Window, _: &mut Context<Self>) -> impl IntoElement {
            let line = || ReadOver { units: self.0.clone(), left: Some(3..12), dim: red() };
            let page = div().p(px(10.)).text_size(px(20.)).line_height(px(27.)).font_weight(FontWeight::BOLD).text_color(blue());
            page.child(div().flex().child(line())).child(div().absolute().top(px(500.)).child(line()))
        }
    }

    #[test]
    fn whats_sung_is_in_its_own_color_and_the_rest_and_the_readings_arent() -> Result<()> {
        let paper = Paper::default();
        let sheet = paper.clone();
        let mut app = HeadlessAppContext::with_platform(Arc::new(Letters), Arc::new(()), move || Ok(Some(Box::new(sheet.clone()))));
        let units = ["明日間:あす", "は"].map(unit).into_iter().collect();
        let page = app.open_window(size(px(200.), px(100.)), |_, cx| cx.new(|_| Page(units)))?;
        app.capture_screenshot(page.into())?;
        // Two dots of the screen for each pixel, 20 from its side and top.
        let reading = [44., 56.].map(|left| ([left, 45., 10., 4.], red()));
        let words = [(20., blue()), (44., red()), (68., red()), (92., red())].map(|(left, color)| ([left, 97., 20., 7.], color));
        assert_eq!(*paper.0.borrow(), [&reading[..], &words].concat());
        Ok(())
    }
}
