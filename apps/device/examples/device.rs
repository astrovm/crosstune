//! What the library sees and hears on this computer, for a look by hand:
//!   cargo run --example device                           what plays, once a second for ten seconds
//!   cargo run --example device sessions 1                what plays, once
//!   cargo run --example device control ID toggle|next|previous|MILLISECONDS
//!   cargo run --example device listen 3                  how loud the microphone is over three seconds
//!   cargo run --example device language "te quiero mucho"

use crosstune_device::{Action, Microphone, Players, SAMPLE_RATE, detect_language};
use std::time::{Duration, Instant};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let args: Vec<&str> = args.iter().map(String::as_str).collect();
    async_io::block_on(async {
        match args[..] {
            [] => sessions(10).await,
            ["sessions", times] => sessions(times.parse()?).await,
            ["control", id, action] => {
                let action = match action {
                    "toggle" => Action::Toggle,
                    "next" => Action::Next,
                    "previous" => Action::Previous,
                    position => Action::Seek(position.parse()?),
                };
                let players = Players::default();
                let sessions = players.sessions().await?;
                let Some(session) = sessions.iter().find(|session| session.id == id) else {
                    return Err(format!("nothing plays in {id}").into());
                };
                Ok(players.control(session, action).await?)
            }
            ["listen", seconds] => {
                let sound = Microphone::default()
                    .listen(Duration::from_secs_f64(seconds.parse()?))
                    .await?;
                let loudest = sound
                    .iter()
                    .map(|sample| sample.unsigned_abs())
                    .max()
                    .unwrap_or(0);
                println!(
                    "{} samples, {:.2} s, the loudest {loudest}",
                    sound.len(),
                    sound.len() as f64 / f64::from(SAMPLE_RATE)
                );
                Ok(())
            }
            ["language", text] => {
                println!("{:?}", detect_language(text));
                Ok(())
            }
            _ => Err("see the top of examples/device.rs".into()),
        }
    })
}

async fn sessions(times: u32) -> Result<(), Box<dyn std::error::Error>> {
    let players = Players::default();
    for time in 0..times {
        if time > 0 {
            async_io::Timer::after(Duration::from_secs(1)).await;
        }
        let asked = Instant::now();
        let sessions = players.sessions().await;
        println!("{} ms: {sessions:#?}", asked.elapsed().as_millis());
    }
    Ok(())
}
