//! The covers' pictures, read here before they're drawn.

use image::{DynamicImage, ImageDecoder, ImageFormat, ImageReader, ImageResult, Limits};
use std::io::Cursor;

/// The biggest a cover is drawn, on a screen that takes two pixels for one.
const DRAWN: u32 = 512;
/// A picture with a side longer than this isn't a cover.
const LONGEST: u32 = 4_096;

/// A picture as it's drawn: still, and no bigger than it's shown. Whole, one of a few bytes can take more memory than the
/// computer has.
pub fn drawn(bytes: &[u8]) -> ImageResult<Vec<u8>> {
    let mut reader = ImageReader::new(Cursor::new(bytes)).with_guessed_format()?;
    let mut limits = Limits::default();
    (limits.max_image_width, limits.max_image_height) = (Some(LONGEST), Some(LONGEST));
    reader.limits(limits);
    let mut decoder = reader.into_decoder()?;
    let turned = decoder.orientation()?;
    let mut picture = DynamicImage::from_decoder(decoder)?;
    picture.apply_orientation(turned);
    // A small one stays as it is: this would make it bigger too.
    let side = picture.width().max(picture.height()).min(DRAWN);
    let mut drawn = Cursor::new(Vec::new());
    picture.thumbnail(side, side).write_to(&mut drawn, ImageFormat::Png)?;
    Ok(drawn.into_inner())
}

#[cfg(test)]
pub mod tests {
    use super::*;
    use image::codecs::gif::GifEncoder;
    use image::codecs::jpeg::JpegEncoder;
    use image::{Frame, GenericImageView, ImageEncoder, Rgba, RgbaImage};

    const RED: Rgba<u8> = Rgba([255, 0, 0, 255]);

    /// A picture of one color, written as `format`.
    pub fn of(width: u32, height: u32, format: ImageFormat) -> ImageResult<Vec<u8>> {
        let mut written = Cursor::new(Vec::new());
        let picture = DynamicImage::from(RgbaImage::from_pixel(width, height, RED));
        let picture = if format == ImageFormat::Jpeg { picture.into_rgb8().into() } else { picture };
        picture.write_to(&mut written, format)?;
        Ok(written.into_inner())
    }

    fn size(bytes: &[u8]) -> ImageResult<(u32, u32)> {
        Ok(image::load_from_memory_with_format(&drawn(bytes)?, ImageFormat::Png)?.dimensions())
    }

    #[test]
    fn a_cover_is_no_bigger_than_its_drawn() -> ImageResult<()> {
        for format in [ImageFormat::Png, ImageFormat::Jpeg, ImageFormat::Gif, ImageFormat::WebP] {
            for (size_of_it, wanted) in
                [((500, 500), (500, 500)), ((512, 40), (512, 40)), ((1_280, 720), (512, 288)), ((30, 513), (30, 512))]
            {
                assert_eq!(size(&of(size_of_it.0, size_of_it.1, format)?)?, wanted, "{format:?}");
            }
        }
        let red = image::load_from_memory(&drawn(&of(600, 600, ImageFormat::Png)?)?)?;
        assert_eq!(red.get_pixel(300, 300), RED);
        Ok(())
    }

    #[test]
    fn one_that_moves_is_still() -> ImageResult<()> {
        let mut moving = Vec::new();
        let frames = [RED, Rgba([0, 0, 255, 255])].map(|color| Frame::new(RgbaImage::from_pixel(8, 8, color)));
        GifEncoder::new(&mut moving).encode_frames(frames)?;
        assert_eq!(image::load_from_memory(&drawn(&moving)?)?.get_pixel(4, 4), RED);
        Ok(())
    }

    #[test]
    fn one_that_was_taken_on_its_side_stands() -> ImageResult<()> {
        // What a camera writes when it was turned a quarter.
        let turned = b"II*\0\x08\0\0\0\x01\0\x12\x01\x03\0\x01\0\0\0\x06\0\0\0\0\0\0\0";
        let mut taken = Vec::new();
        let mut camera = JpegEncoder::new(&mut taken);
        assert!(camera.set_exif_metadata(turned.to_vec()).is_ok());
        camera.encode_image(&DynamicImage::new_rgb8(40, 20))?;
        assert_eq!(size(&taken)?, (20, 40));
        Ok(())
    }

    #[test]
    fn one_that_says_its_huge_is_none() -> ImageResult<()> {
        // A few bytes, for as many pixels as they say.
        let saying = |width: u16, height: u16| {
            let (width, height) = (width.to_le_bytes(), height.to_le_bytes());
            [b"GIF89a", &width[..], &height, b"\x80\0\0\0\0\0\xff\xff\xff,\0\0\0\0", &width, &height, b"\0\x02\x02D\x01\0;"].concat()
        };
        assert_eq!(size(&saying(1, 1))?, (1, 1));
        for (width, height) in [(40_000, 40_000), (4_097, 1), (1, 4_097)] {
            assert!(drawn(&saying(width, height)).is_err(), "{width}, {height}");
        }
        for at_most in [(4_096, 1), (1, 4_096)] {
            assert!(drawn(&of(at_most.0, at_most.1, ImageFormat::Png)?).is_ok(), "{at_most:?}");
        }
        Ok(())
    }

    #[test]
    fn what_isnt_a_picture_is_none() {
        for other in ["", "<html>Error</html>", "<svg xmlns='http://www.w3.org/2000/svg' width='40000' height='40000'/>"] {
            assert!(drawn(other.as_bytes()).is_err(), "{other}");
        }
    }
}
