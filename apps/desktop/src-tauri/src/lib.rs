#[cfg(feature = "desktop")]
mod desktop;
pub mod transport;
#[cfg(feature = "voice")]
pub mod voice;
#[cfg(feature = "desktop")]
pub use desktop::run;

pub mod local_http;
pub mod private_storage;
pub mod storage;

pub mod feedback;
pub mod updates;

pub mod input;

pub mod audio_queue;

pub mod ssh;
pub mod ssh_config;

pub mod transcript;

pub mod platform;

pub mod dictionary;

#[cfg(windows)]
pub mod app_identity;
pub mod pin;

pub mod browser;
pub mod editor;

pub mod local_sessions;

pub mod sync;

/// Lower-case hex text of a digest or any other bytes.
pub(crate) fn hex(bytes: impl AsRef<[u8]>) -> String {
    use std::fmt::Write;
    let bytes = bytes.as_ref();
    let mut text = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        let _ = write!(text, "{byte:02x}");
    }
    text
}

#[cfg(test)]
mod tests {
    use sha2::{Digest, Sha256};

    #[test]
    fn hex_matches_the_published_sha256_of_abc() {
        assert_eq!(
            super::hex(Sha256::digest(b"abc")),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(super::hex([0u8, 0x0f, 0xa0]), "000fa0");
    }
}
