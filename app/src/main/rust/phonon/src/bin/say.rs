//! Speaks each line of a file off the phone, to measure and compare. usage: say dir voices.txt lines.txt outdir pace...
//! voices.txt: a name and a voice file per line, with a tab between.
use std::io::Write;
use std::path::Path;
use std::time::Instant;
use vox_phonon::Phonon;

fn main() -> Result<(), String> {
    let a: Vec<String> = std::env::args().collect();
    let read = |p: &str| std::fs::read_to_string(p).map_err(|e| format!("{p}: {e}"));
    let t = Instant::now();
    let phonon = Phonon::open(Path::new(&a[1]))?;
    println!("LOADED {:.2} s", t.elapsed().as_secs_f64());
    let lines: Vec<String> = read(&a[3])?.lines().filter(|l| !l.trim().is_empty()).map(String::from).collect();
    for v in read(&a[2])?.lines().filter(|l| !l.is_empty()) {
        let (name, path) = v.split_once('\t').ok_or("name, tab, file")?;
        phonon.add_voice(name, Path::new(path))?;
        for pace in &a[5..] {
            let p: f32 = pace.parse().map_err(|_| "pace")?;
            let (mut speech, mut made, mut firsts) = (0.0, 0.0, vec![]);
            for (i, line) in lines.iter().enumerate() {
                let (t, mut first, mut pcm) = (Instant::now(), None, Vec::<f32>::new());
                phonon.speak(line, name, p, 0.3, 7, &mut |x| {
                    first.get_or_insert(t.elapsed().as_secs_f64());
                    pcm.extend_from_slice(x);
                    true
                })?;
                made += t.elapsed().as_secs_f64();
                speech += pcm.len() as f64 / phonon.sample_rate as f64;
                firsts.push(format!("{:.2}", first.unwrap_or(0.0)));
                let mut f = std::fs::File::create(format!("{}/{name}_{pace}_{i}.f32", a[4])).map_err(|e| e.to_string())?;
                f.write_all(&pcm.iter().flat_map(|s| s.to_le_bytes()).collect::<Vec<u8>>()).map_err(|e| e.to_string())?;
            }
            println!("MADE {name} {pace} {speech:.2} {made:.2} first {}", firsts.join(" "));
        }
    }
    Ok(())
}
