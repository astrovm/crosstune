use std::fmt;

/// Why something couldn't be done.
#[derive(Clone, Debug, PartialEq)]
pub enum Error {
    /// The person said no to the microphone, or the system did for them.
    MicrophoneDenied,
    /// There's no microphone, or it gives no sound.
    MicrophoneUnavailable,
    /// The person said no to reading the players, on macOS.
    MusicDenied,
    /// Anything else, as the system says it.
    Failed(String),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::MicrophoneDenied => f.write_str("the microphone isn't allowed"),
            Error::MicrophoneUnavailable => f.write_str("there's no microphone to hear with"),
            Error::MusicDenied => f.write_str("reading the players isn't allowed"),
            Error::Failed(why) => f.write_str(why),
        }
    }
}

impl std::error::Error for Error {}

/// An [error] of the system's that says no more to the app than its text.
pub fn failed(error: impl fmt::Display) -> Error {
    Error::Failed(error.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn says_why() {
        assert_eq!(
            Error::MicrophoneDenied.to_string(),
            "the microphone isn't allowed"
        );
        assert_eq!(
            Error::MicrophoneUnavailable.to_string(),
            "there's no microphone to hear with"
        );
        assert_eq!(
            Error::MusicDenied.to_string(),
            "reading the players isn't allowed"
        );
        assert_eq!(Error::Failed("no bus".into()).to_string(), "no bus");
        assert_eq!(failed(fmt::Error), Error::Failed(fmt::Error.to_string()));
    }
}
