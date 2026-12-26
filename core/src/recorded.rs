//! The answers the core and the Android app both keep to, in `tests/answers`: a text on each line, then what's read in it.
//! The app's `CoreAnswersTest` reads the same files, so neither changes alone.

use flate2::read::GzDecoder;
use std::collections::HashMap;
use std::fs::File;
use std::io::Read;

pub(crate) fn escaped(text: &str) -> String {
    text.replace('\\', r"\\").replace('\t', r"\t").replace('\n', r"\n").replace('\r', r"\r")
}

pub(crate) fn unescaped(written: &str) -> String {
    let mut letters = written.chars();
    let mut text = String::new();
    while let Some(letter) = letters.next() {
        text.extend(if letter == '\\' {
            letters.next().map(|named| match named {
                't' => '\t',
                'n' => '\n',
                'r' => '\r',
                other => other,
            })
        } else {
            Some(letter)
        });
    }
    text
}

/// One answer as the file writes it: "=" is the text itself, and `\-` is none.
pub(crate) fn cell(answer: Option<&str>, text: &str) -> String {
    match answer {
        None => r"\-".to_string(),
        Some(answer) if answer == text => "=".to_string(),
        Some("=") => r"\=".to_string(),
        Some(answer) => escaped(answer),
    }
}

pub(crate) fn list(answers: impl IntoIterator<Item = String>) -> String {
    answers.into_iter().map(|answer| escaped(&answer)).collect::<Vec<_>>().join("\u{1f}")
}

pub(crate) fn flag(answer: bool) -> char {
    if answer { '1' } else { '0' }
}

/// Sorted as Kotlin sorts, by UTF-16 units.
pub(crate) fn sorted(answers: impl IntoIterator<Item = String>) -> Vec<String> {
    let mut answers: Vec<String> = answers.into_iter().collect();
    answers.sort_by(|one, other| one.encode_utf16().cmp(other.encode_utf16()));
    answers
}

pub(crate) fn flags(answers: &[bool]) -> String {
    answers.iter().map(|&answer| flag(answer)).collect()
}

/// A file as it's written.
pub(crate) fn read(name: &str) -> std::io::Result<String> {
    let mut file = String::new();
    GzDecoder::new(File::open(format!("{}/tests/answers/{name}.tsv.gz", env!("CARGO_MANIFEST_DIR")))?).read_to_string(&mut file)?;
    Ok(file)
}

/// How the app reads texts with the dictionaries the core doesn't have, by the column of `readings.tsv.gz` that has it.
pub(crate) fn readings(column: &str) -> std::io::Result<HashMap<String, String>> {
    let file = read("readings")?;
    let mut lines = file.lines();
    let at = lines.next().and_then(|columns| columns.split('\t').position(|named| named == column));
    let read = |line: &str| {
        let text = unescaped(line.split('\t').next()?);
        let said = line.split('\t').nth(at?)?;
        Some((text.clone(), if said == "=" { text } else { unescaped(said) }))
    };
    Ok(lines.filter_map(read).collect())
}

/// Holds what `answers` reads in each text of a file, given the one after it, to what the file keeps.
pub(crate) fn compare(name: &str, answers: fn(&str, &str) -> Vec<String>) -> std::io::Result<()> {
    let file = read(name)?;
    let mut lines = file.split_terminator('\n');
    let columns: Vec<&str> = lines.next().unwrap_or_default().split('\t').collect();
    let rows: Vec<Vec<&str>> = lines.map(|line| line.split('\t').collect()).collect();
    let texts: Vec<String> = rows.iter().map(|row| unescaped(row[0])).collect();
    let threads = std::thread::available_parallelism().map_or(1, |threads| threads.get().min(6));
    let part = rows.len().div_ceil(threads).max(1);
    let wrong: Vec<String> = std::thread::scope(|scope| {
        let parts: Vec<_> = (0..rows.len())
            .step_by(part)
            .map(|start| {
                let (rows, texts, columns) = (&rows, &texts, &columns);
                scope.spawn(move || {
                    let mut wrong = Vec::new();
                    for at in start..rows.len().min(start + part) {
                        let read = answers(&texts[at], &texts[(at + 1) % texts.len()]);
                        assert_eq!((read.len(), rows[at].len()), (columns.len(), columns.len()));
                        for (column, (ours, theirs)) in columns.iter().zip(read.iter().zip(&rows[at])) {
                            if ours != theirs {
                                wrong.push(format!("{column}\t{}\tcore {ours}\tapp {theirs}", rows[at][0]));
                            }
                        }
                    }
                    wrong
                })
            })
            .collect();
        parts.into_iter().flat_map(|part| part.join().unwrap_or_else(|error| std::panic::resume_unwind(error))).collect()
    });
    // Only the first are shown, so a file named here gets them all.
    if let Ok(to) = std::env::var("DIFFERENCES") {
        std::fs::write(to, wrong.join("\n"))?;
    }
    let shown = wrong.iter().take(60).map(String::as_str).collect::<Vec<_>>().join("\n");
    assert!(!rows.is_empty() && wrong.is_empty(), "{} answers differ:\n{shown}", wrong.len());
    Ok(())
}
