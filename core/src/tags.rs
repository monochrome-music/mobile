use std::fs::File;
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

const VENDOR: &str = "Monochrome";

#[derive(Debug, Clone, Default)]
pub(crate) struct Cover {
    pub data: Vec<u8>,
    pub mime: String,
}

#[derive(Debug, Clone, Default)]
pub(crate) struct TagSet {
    pub title: String,
    pub artists: Vec<String>,
    pub album: Option<String>,
    pub album_artist: Option<String>,
    pub track_number: Option<i32>,
    pub track_total: Option<i32>,
    pub disc_number: Option<i32>,
    pub date: Option<String>,
    pub isrc: Option<String>,
    pub label: Option<String>,
    pub copyright: Option<String>,
    pub explicit: bool,
    pub extra: Vec<(String, String)>,
    pub cover: Option<Cover>,
}

impl TagSet {
    fn artist(&self) -> Option<String> {
        if self.artists.is_empty() {
            None
        } else {
            Some(self.artists.join(", "))
        }
    }

    fn comments(&self) -> Vec<(String, String)> {
        let mut out: Vec<(String, String)> = vec![("TITLE".into(), self.title.clone())];
        if let Some(a) = self.artist() {
            out.push(("ARTIST".into(), a));
        }
        let fields = [
            ("ALBUM", self.album.clone()),
            ("ALBUMARTIST", self.album_artist.clone()),
            ("TRACKNUMBER", self.track_number.filter(|n| *n > 0).map(|n| n.to_string())),
            ("TRACKTOTAL", self.track_total.filter(|n| *n > 0).map(|n| n.to_string())),
            ("DISCNUMBER", self.disc_number.filter(|n| *n > 0).map(|n| n.to_string())),
            ("DATE", self.date.clone()),
            ("ISRC", self.isrc.clone()),
            ("LABEL", self.label.clone()),
            ("COPYRIGHT", self.copyright.clone()),
        ];
        out.extend(fields.into_iter().filter_map(|(k, v)| v.filter(|s| !s.is_empty()).map(|v| (k.to_string(), v))));
        if self.explicit {
            out.push(("ITUNESADVISORY".into(), "1".into()));
        }
        out.extend(self.extra.iter().filter(|(_, v)| !v.is_empty()).cloned());
        out
    }
}

pub(crate) fn image_mime(b: &[u8]) -> &'static str {
    if b.starts_with(&[0x89, b'P', b'N', b'G']) {
        "image/png"
    } else {
        "image/jpeg"
    }
}

pub(crate) fn write_tags(path: &Path, tags: &TagSet) -> io::Result<bool> {
    let mut head = [0u8; 12];
    let n = File::open(path)?.read(&mut head)?;
    let head = &head[..n];
    if head.starts_with(b"ID3") {
        return Ok(flac(path, tags)? || mp3(path, tags)?);
    }
    if head.starts_with(b"fLaC") {
        return flac(path, tags);
    }
    if mpeg_audio(head) {
        return mp3(path, tags);
    }
    if head.len() >= 8 && &head[4..8] == b"ftyp" {
        return mp4(path, tags);
    }
    if head.starts_with(b"OggS") {
        return ogg(path, tags);
    }
    Ok(false)
}

fn temp_path(path: &Path) -> PathBuf {
    let mut p = path.as_os_str().to_owned();
    p.push(".tagging");
    PathBuf::from(p)
}

fn finish(tmp: &Path, path: &Path, mut w: BufWriter<File>) -> io::Result<bool> {
    w.flush()?;
    drop(w);
    std::fs::rename(tmp, path)?;
    Ok(true)
}

fn bad() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "unsupported file")
}

fn vorbis_body(tags: &TagSet) -> Vec<u8> {
    let comments = tags.comments();
    let mut b = Vec::new();
    b.extend((VENDOR.len() as u32).to_le_bytes());
    b.extend(VENDOR.as_bytes());
    let mut count = comments.len() as u32;
    let picture = tags.cover.as_ref().map(|c| format!("METADATA_BLOCK_PICTURE={}", base64(&picture_body(c))));
    if picture.is_some() {
        count += 1;
    }
    b.extend(count.to_le_bytes());
    for (k, v) in comments {
        let s = format!("{k}={v}");
        b.extend((s.len() as u32).to_le_bytes());
        b.extend(s.as_bytes());
    }
    if let Some(p) = picture {
        b.extend((p.len() as u32).to_le_bytes());
        b.extend(p.as_bytes());
    }
    b
}

fn vorbis_body_flac(tags: &TagSet) -> Vec<u8> {
    let comments = tags.comments();
    let mut b = Vec::new();
    b.extend((VENDOR.len() as u32).to_le_bytes());
    b.extend(VENDOR.as_bytes());
    b.extend((comments.len() as u32).to_le_bytes());
    for (k, v) in comments {
        let s = format!("{k}={v}");
        b.extend((s.len() as u32).to_le_bytes());
        b.extend(s.as_bytes());
    }
    b
}

fn picture_body(c: &Cover) -> Vec<u8> {
    let mut b = Vec::new();
    b.extend(3u32.to_be_bytes());
    b.extend((c.mime.len() as u32).to_be_bytes());
    b.extend(c.mime.as_bytes());
    b.extend(0u32.to_be_bytes());
    b.extend([0u8; 16]);
    b.extend((c.data.len() as u32).to_be_bytes());
    b.extend(&c.data);
    b
}

fn flac_block(kind: u8, last: bool, body: &[u8]) -> Vec<u8> {
    let len = body.len() as u32;
    let mut b = vec![kind | if last { 0x80 } else { 0 }, (len >> 16) as u8, (len >> 8) as u8, len as u8];
    b.extend(body);
    b
}

fn flac(path: &Path, tags: &TagSet) -> io::Result<bool> {
    let mut r = BufReader::new(File::open(path)?);
    let mut magic = [0u8; 4];
    r.read_exact(&mut magic)?;
    if &magic[..3] == b"ID3" {
        let mut rest = [0u8; 6];
        r.read_exact(&mut rest)?;
        let size = rest[2..6].iter().fold(0u64, |acc, b| (acc << 7) | (*b & 0x7f) as u64);
        let footer = if rest[1] & 0x10 != 0 { 10 } else { 0 };
        r.seek(SeekFrom::Start(10 + size + footer))?;
        r.read_exact(&mut magic)?;
    }
    if &magic != b"fLaC" {
        return Ok(false);
    }
    let mut kept: Vec<(u8, Vec<u8>)> = Vec::new();
    loop {
        let mut h = [0u8; 4];
        r.read_exact(&mut h)?;
        let kind = h[0] & 0x7f;
        let len = ((h[1] as usize) << 16) | ((h[2] as usize) << 8) | h[3] as usize;
        let mut body = vec![0u8; len];
        r.read_exact(&mut body)?;
        if !matches!(kind, 1 | 4 | 6) {
            kept.push((kind, body));
        }
        if h[0] & 0x80 != 0 {
            break;
        }
        if kind == 127 {
            return Err(bad());
        }
    }
    if kept.first().map(|k| k.0) != Some(0) {
        return Ok(false);
    }
    let pic = tags.cover.as_ref().map(picture_body).filter(|p| p.len() < 1 << 24);
    let tmp = temp_path(path);
    let mut w = BufWriter::new(File::create(&tmp)?);
    w.write_all(b"fLaC")?;
    for (kind, body) in &kept {
        w.write_all(&flac_block(*kind, false, body))?;
    }
    w.write_all(&flac_block(4, false, &vorbis_body_flac(tags)))?;
    if let Some(p) = pic {
        w.write_all(&flac_block(6, false, &p))?;
    }
    w.write_all(&flac_block(1, true, &[0u8; 1024]))?;
    io::copy(&mut r, &mut w)?;
    finish(&tmp, path, w)
}

fn mpeg_audio(b: &[u8]) -> bool {
    b.len() >= 2 && b[0] == 0xff && b[1] & 0xe0 == 0xe0 && b[1] & 0x06 == 0x02
}

fn syncsafe(n: usize) -> [u8; 4] {
    [(n >> 21) as u8 & 0x7f, (n >> 14) as u8 & 0x7f, (n >> 7) as u8 & 0x7f, n as u8 & 0x7f]
}

fn id3_frame(kind: &[u8; 4], body: &[u8]) -> Vec<u8> {
    let mut b = kind.to_vec();
    b.extend(syncsafe(body.len()));
    b.extend([0, 0]);
    b.extend(body);
    b
}

fn id3_frames(tag: &[u8]) -> Vec<([u8; 4], Vec<u8>)> {
    let mut out = Vec::new();
    if tag.len() < 10 || !matches!(tag[3], 3 | 4) || tag[5] & 0xc0 != 0 {
        return out;
    }
    let mut b = &tag[10..];
    while b.len() > 10 && b[..4].iter().all(|c| c.is_ascii_uppercase() || c.is_ascii_digit()) {
        let shift = if tag[3] == 4 { 7 } else { 8 };
        let size = b[4..8].iter().fold(0usize, |a, c| (a << shift) | *c as usize);
        if size > b.len() - 10 {
            break;
        }
        let kind: [u8; 4] = b[..4].try_into().unwrap();
        if b[8..10] == [0, 0] && size > 0 {
            out.push((if &kind == b"TYER" { *b"TDRC" } else { kind }, b[10..10 + size].to_vec()));
        }
        b = &b[10 + size..];
    }
    out
}

fn id3(tags: &TagSet, old: &[([u8; 4], Vec<u8>)]) -> Vec<u8> {
    let track = tags.track_number.filter(|n| *n > 0).map(|n| match tags.track_total.filter(|t| *t > 0) {
        Some(t) => format!("{n}/{t}"),
        None => n.to_string(),
    });
    let fields = [
        (b"TIT2", Some(tags.title.clone())),
        (b"TPE1", tags.artist()),
        (b"TALB", tags.album.clone()),
        (b"TPE2", tags.album_artist.clone()),
        (b"TRCK", track),
        (b"TPOS", tags.disc_number.filter(|n| *n > 0).map(|n| n.to_string())),
        (b"TDRC", tags.date.clone()),
        (b"TSRC", tags.isrc.clone()),
        (b"TPUB", tags.label.clone()),
        (b"TCOP", tags.copyright.clone()),
    ];
    let mut frames = Vec::new();
    let mut written: Vec<[u8; 4]> = Vec::new();
    for (kind, v) in fields {
        if let Some(v) = v.filter(|s| !s.is_empty()) {
            written.push(*kind);
            frames.extend(id3_frame(kind, &[b"\x03", v.as_bytes()].concat()));
        }
    }
    let advisory = tags.explicit.then(|| ("ITUNESADVISORY".to_string(), "1".to_string()));
    for (k, v) in tags.extra.iter().cloned().chain(advisory).filter(|(_, v)| !v.is_empty()) {
        frames.extend(id3_frame(b"TXXX", &[b"\x03", k.as_bytes(), b"\0", v.as_bytes()].concat()));
    }
    if let Some(c) = &tags.cover {
        frames.extend(id3_frame(b"APIC", &[b"\0", c.mime.as_bytes(), b"\0\x03\0", &c.data].concat()));
        written.push(*b"APIC");
    }
    for (kind, body) in old {
        let known = matches!(kind, b"COMM" | b"USLT" | b"APIC") || (kind[0] == b'T' && !matches!(kind, b"TXXX" | b"TLEN" | b"TSIZ" | b"TDAT" | b"TIME" | b"TRDA" | b"TORY"));
        if known && !written.contains(kind) {
            frames.extend(id3_frame(kind, body));
        }
    }
    let mut b = b"ID3\x04\0\0".to_vec();
    b.extend(syncsafe(frames.len()));
    b.extend(frames);
    b
}

fn mp3(path: &Path, tags: &TagSet) -> io::Result<bool> {
    let mut r = BufReader::new(File::open(path)?);
    let mut head = [0u8; 10];
    r.read_exact(&mut head)?;
    let start = if head.starts_with(b"ID3") {
        let size = head[6..10].iter().fold(0u64, |acc, b| (acc << 7) | (*b & 0x7f) as u64);
        10 + size + if head[5] & 0x10 != 0 { 10 } else { 0 }
    } else {
        0
    };
    let mut old = Vec::new();
    if start > 0 && start <= 1 << 25 {
        r.seek(SeekFrom::Start(0))?;
        r.by_ref().take(start).read_to_end(&mut old)?;
    }
    r.seek(SeekFrom::Start(start))?;
    let mut sync = [0u8; 2];
    if r.read_exact(&mut sync).is_err() || !mpeg_audio(&sync) {
        return Ok(false);
    }
    let tag = id3(tags, &id3_frames(&old));
    if tag.len() >= 1 << 28 {
        return Ok(false);
    }
    let tmp = temp_path(path);
    let mut w = BufWriter::new(File::create(&tmp)?);
    w.write_all(&tag)?;
    w.write_all(&sync)?;
    io::copy(&mut r, &mut w)?;
    finish(&tmp, path, w)
}

struct BoxRef {
    kind: [u8; 4],
    start: u64,
    size: u64,
}

fn read_boxes(r: &mut (impl Read + Seek), end: u64) -> io::Result<Vec<BoxRef>> {
    let mut out = Vec::new();
    let mut pos = 0u64;
    while pos + 8 <= end {
        r.seek(SeekFrom::Start(pos))?;
        let mut h = [0u8; 8];
        r.read_exact(&mut h)?;
        let mut size = u32::from_be_bytes([h[0], h[1], h[2], h[3]]) as u64;
        let kind = [h[4], h[5], h[6], h[7]];
        if size == 1 {
            let mut l = [0u8; 8];
            r.read_exact(&mut l)?;
            size = u64::from_be_bytes(l);
        } else if size == 0 {
            size = end - pos;
        }
        if size < 8 || pos + size > end {
            return Err(bad());
        }
        out.push(BoxRef { kind, start: pos, size });
        pos += size;
    }
    Ok(out)
}

fn children(b: &[u8]) -> Option<Vec<(usize, usize)>> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    while pos + 8 <= b.len() {
        let size = u32::from_be_bytes([b[pos], b[pos + 1], b[pos + 2], b[pos + 3]]) as usize;
        let size = if size == 0 { b.len() - pos } else { size };
        if size < 8 || pos + size > b.len() {
            return None;
        }
        out.push((pos, size));
        pos += size;
    }
    Some(out)
}

fn mp4_box(kind: &[u8], body: &[u8]) -> Vec<u8> {
    let mut b = ((body.len() + 8) as u32).to_be_bytes().to_vec();
    b.extend(kind);
    b.extend(body);
    b
}

fn data_atom(kind: u32, payload: &[u8]) -> Vec<u8> {
    let mut body = kind.to_be_bytes().to_vec();
    body.extend(0u32.to_be_bytes());
    body.extend(payload);
    mp4_box(b"data", &body)
}

fn text_item(kind: &[u8], v: &str) -> Vec<u8> {
    mp4_box(kind, &data_atom(1, v.as_bytes()))
}

fn free_item(name: &str, v: &str) -> Vec<u8> {
    let mut body = mp4_box(b"mean", &[&[0u8; 4][..], b"com.apple.iTunes"].concat());
    body.extend(mp4_box(b"name", &[&[0u8; 4][..], name.as_bytes()].concat()));
    body.extend(data_atom(1, v.as_bytes()));
    mp4_box(b"----", &body)
}

fn ilst(tags: &TagSet) -> Vec<u8> {
    let mut items = text_item(b"\xa9nam", &tags.title);
    if let Some(a) = tags.artist() {
        items.extend(text_item(b"\xa9ART", &a));
    }
    if let Some(a) = tags.album.as_deref().filter(|s| !s.is_empty()) {
        items.extend(text_item(b"\xa9alb", a));
    }
    if let Some(a) = tags.album_artist.as_deref().filter(|s| !s.is_empty()) {
        items.extend(text_item(b"aART", a));
    }
    if let Some(d) = tags.date.as_deref().filter(|s| !s.is_empty()) {
        items.extend(text_item(b"\xa9day", d));
    }
    if let Some(n) = tags.track_number.filter(|n| *n > 0) {
        let n = (n as u16).to_be_bytes();
        let t = (tags.track_total.unwrap_or(0).max(0) as u16).to_be_bytes();
        items.extend(mp4_box(b"trkn", &data_atom(0, &[0, 0, n[0], n[1], t[0], t[1], 0, 0])));
    }
    if let Some(n) = tags.disc_number.filter(|n| *n > 0) {
        let n = (n as u16).to_be_bytes();
        items.extend(mp4_box(b"disk", &data_atom(0, &[0, 0, n[0], n[1], 0, 0])));
    }
    if tags.explicit {
        items.extend(mp4_box(b"rtng", &data_atom(21, &[1])));
    }
    if let Some(c) = tags.copyright.as_deref().filter(|s| !s.is_empty()) {
        items.extend(text_item(b"cprt", c));
    }
    items.extend(text_item(b"\xa9too", VENDOR));
    if let Some(l) = tags.label.as_deref().filter(|s| !s.is_empty()) {
        items.extend(free_item("LABEL", l));
    }
    if let Some(i) = tags.isrc.as_deref().filter(|s| !s.is_empty()) {
        items.extend(free_item("ISRC", i));
    }
    for (k, v) in tags.extra.iter().filter(|(_, v)| !v.is_empty()) {
        items.extend(free_item(k, v));
    }
    if let Some(c) = &tags.cover {
        items.extend(mp4_box(b"covr", &data_atom(if c.mime == "image/png" { 14 } else { 13 }, &c.data)));
    }
    mp4_box(b"ilst", &items)
}

fn meta_box(tags: &TagSet) -> Vec<u8> {
    let mut hdlr = vec![0u8; 8];
    hdlr.extend(b"mdirappl");
    hdlr.extend([0u8; 9]);
    let mut body = vec![0u8; 4];
    body.extend(mp4_box(b"hdlr", &hdlr));
    body.extend(ilst(tags));
    mp4_box(b"meta", &body)
}

fn rebuild_moov(moov: &[u8], tags: &TagSet) -> Option<Vec<u8>> {
    let body = &moov[8..];
    let mut out = Vec::new();
    let mut had_udta = false;
    for (pos, size) in children(body)? {
        let child = &body[pos..pos + size];
        if &child[4..8] == b"udta" {
            had_udta = true;
            let mut udta = Vec::new();
            for (p, s) in children(&child[8..])? {
                let c = &child[8 + p..8 + p + s];
                if &c[4..8] != b"meta" {
                    udta.extend(c);
                }
            }
            udta.extend(meta_box(tags));
            out.extend(mp4_box(b"udta", &udta));
        } else {
            out.extend(child);
        }
    }
    if !had_udta {
        out.extend(mp4_box(b"udta", &meta_box(tags)));
    }
    Some(mp4_box(b"moov", &out))
}

fn patch_offsets(b: &mut [u8], delta: i64) -> Option<()> {
    for (pos, size) in children(b)? {
        let kind: [u8; 4] = b[pos + 4..pos + 8].try_into().ok()?;
        let inner = &mut b[pos + 8..pos + size];
        match &kind {
            b"trak" | b"mdia" | b"minf" | b"stbl" => patch_offsets(inner, delta)?,
            b"stco" => {
                let n = u32::from_be_bytes(inner.get(4..8)?.try_into().ok()?) as usize;
                for i in 0..n {
                    let at = 8 + i * 4;
                    let v = u32::from_be_bytes(inner.get(at..at + 4)?.try_into().ok()?) as i64 + delta;
                    inner[at..at + 4].copy_from_slice(&u32::try_from(v).ok()?.to_be_bytes());
                }
            }
            b"co64" => {
                let n = u32::from_be_bytes(inner.get(4..8)?.try_into().ok()?) as usize;
                for i in 0..n {
                    let at = 8 + i * 8;
                    let v = u64::from_be_bytes(inner.get(at..at + 8)?.try_into().ok()?) as i64 + delta;
                    inner[at..at + 8].copy_from_slice(&(v as u64).to_be_bytes());
                }
            }
            _ => {}
        }
    }
    Some(())
}

fn patch_moof(b: &mut [u8], delta: i64) -> Option<()> {
    for (pos, size) in children(b)? {
        let kind: [u8; 4] = b[pos + 4..pos + 8].try_into().ok()?;
        let inner = &mut b[pos + 8..pos + size];
        match &kind {
            b"traf" => patch_moof(inner, delta)?,
            b"tfhd" => {
                let flags = u32::from_be_bytes(inner.get(0..4)?.try_into().ok()?) & 0xffffff;
                if flags & 1 != 0 {
                    let v = u64::from_be_bytes(inner.get(8..16)?.try_into().ok()?) as i64 + delta;
                    inner[8..16].copy_from_slice(&(v as u64).to_be_bytes());
                }
            }
            _ => {}
        }
    }
    Some(())
}

fn mp4(path: &Path, tags: &TagSet) -> io::Result<bool> {
    let mut r = BufReader::new(File::open(path)?);
    let len = r.get_ref().metadata()?.len();
    let boxes = read_boxes(&mut r, len)?;
    let Some(mi) = boxes.iter().position(|b| &b.kind == b"moov") else { return Ok(false) };
    let moov_ref = &boxes[mi];
    if moov_ref.size > 64 << 20 {
        return Ok(false);
    }
    let mut moov = vec![0u8; moov_ref.size as usize];
    r.seek(SeekFrom::Start(moov_ref.start))?;
    r.read_exact(&mut moov)?;
    if u32::from_be_bytes([moov[0], moov[1], moov[2], moov[3]]) == 1 {
        return Ok(false);
    }
    let Some(mut next) = rebuild_moov(&moov, tags) else { return Ok(false) };
    let delta = next.len() as i64 - moov.len() as i64;
    let data_after = boxes[mi + 1..].iter().any(|b| &b.kind == b"mdat" || &b.kind == b"moof");
    if data_after && delta != 0 {
        let body_len = next.len();
        if patch_offsets(&mut next[8..body_len], delta).is_none() {
            return Ok(false);
        }
    }
    let tmp = temp_path(path);
    let mut w = BufWriter::new(File::create(&tmp)?);
    for (i, b) in boxes.iter().enumerate() {
        if i == mi {
            w.write_all(&next)?;
            continue;
        }
        r.seek(SeekFrom::Start(b.start))?;
        if &b.kind == b"moof" && i > mi && delta != 0 && b.size < 16 << 20 {
            let mut buf = vec![0u8; b.size as usize];
            r.read_exact(&mut buf)?;
            let n = buf.len();
            if patch_moof(&mut buf[8..n], delta).is_none() {
                drop(w);
                let _ = std::fs::remove_file(&tmp);
                return Ok(false);
            }
            w.write_all(&buf)?;
        } else {
            io::copy(&mut (&mut r).take(b.size), &mut w)?;
        }
    }
    finish(&tmp, path, w)
}

struct Page {
    header_type: u8,
    granule: u64,
    serial: u32,
    seq: u32,
    lacing: Vec<u8>,
    data: Vec<u8>,
}

fn read_page(r: &mut impl Read) -> io::Result<Option<Page>> {
    let mut h = [0u8; 27];
    match r.read_exact(&mut h) {
        Ok(()) => {}
        Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => return Ok(None),
        Err(e) => return Err(e),
    }
    if &h[0..4] != b"OggS" {
        return Err(bad());
    }
    let mut lacing = vec![0u8; h[26] as usize];
    r.read_exact(&mut lacing)?;
    let len: usize = lacing.iter().map(|l| *l as usize).sum();
    let mut data = vec![0u8; len];
    r.read_exact(&mut data)?;
    Ok(Some(Page {
        header_type: h[5],
        granule: u64::from_le_bytes(h[6..14].try_into().unwrap()),
        serial: u32::from_le_bytes(h[14..18].try_into().unwrap()),
        seq: u32::from_le_bytes(h[18..22].try_into().unwrap()),
        lacing,
        data,
    }))
}

fn crc_table() -> [u32; 256] {
    let mut t = [0u32; 256];
    for (i, e) in t.iter_mut().enumerate() {
        let mut c = (i as u32) << 24;
        for _ in 0..8 {
            c = if c & 0x8000_0000 != 0 { (c << 1) ^ 0x04c1_1db7 } else { c << 1 };
        }
        *e = c;
    }
    t
}

fn encode_page(p: &Page, table: &[u32; 256]) -> Vec<u8> {
    let mut b = Vec::with_capacity(27 + p.lacing.len() + p.data.len());
    b.extend(b"OggS");
    b.push(0);
    b.push(p.header_type);
    b.extend(p.granule.to_le_bytes());
    b.extend(p.serial.to_le_bytes());
    b.extend(p.seq.to_le_bytes());
    b.extend([0u8; 4]);
    b.push(p.lacing.len() as u8);
    b.extend(&p.lacing);
    b.extend(&p.data);
    let crc = b.iter().fold(0u32, |c, x| (c << 8) ^ table[(((c >> 24) as u8) ^ x) as usize]);
    b[22..26].copy_from_slice(&crc.to_le_bytes());
    b
}

fn paginate(packet: &[u8], serial: u32, seq: &mut u32, first: bool) -> Vec<Page> {
    let mut lacing: Vec<u8> = vec![255; packet.len() / 255];
    lacing.push((packet.len() % 255) as u8);
    let mut pages = Vec::new();
    let mut offset = 0usize;
    let chunks: Vec<&[u8]> = lacing.chunks(255).collect();
    for (i, chunk) in chunks.iter().enumerate() {
        let len: usize = chunk.iter().map(|l| *l as usize).sum();
        let ends = i == chunks.len() - 1;
        let mut header_type = if i > 0 { 1 } else { 0 };
        if first && i == 0 {
            header_type |= 2;
        }
        pages.push(Page {
            header_type,
            granule: if ends { 0 } else { u64::MAX },
            serial,
            seq: *seq,
            lacing: chunk.to_vec(),
            data: packet[offset..offset + len].to_vec(),
        });
        offset += len;
        *seq += 1;
    }
    pages
}

fn ogg(path: &Path, tags: &TagSet) -> io::Result<bool> {
    let mut r = BufReader::new(File::open(path)?);
    let mut packets: Vec<Vec<u8>> = Vec::new();
    let mut current: Vec<u8> = Vec::new();
    let mut serial = None;
    let mut wanted = usize::MAX;
    let mut header_pages = 0u32;
    while packets.len() < wanted {
        let Some(p) = read_page(&mut r)? else { return Ok(false) };
        if *serial.get_or_insert(p.serial) != p.serial {
            return Ok(false);
        }
        header_pages += 1;
        let mut off = 0usize;
        for l in &p.lacing {
            current.extend(&p.data[off..off + *l as usize]);
            off += *l as usize;
            if *l < 255 {
                packets.push(std::mem::take(&mut current));
                if packets.len() == 1 {
                    wanted = if packets[0].starts_with(b"OpusHead") {
                        2
                    } else if packets[0].starts_with(b"\x01vorbis") {
                        3
                    } else {
                        return Ok(false);
                    };
                }
            }
        }
        if packets.len() > wanted || (packets.len() == wanted && (!current.is_empty() || p.lacing.last() == Some(&255))) {
            return Ok(false);
        }
    }
    let serial = serial.unwrap_or(0);
    let opus = wanted == 2;
    let mut comment = if opus { b"OpusTags".to_vec() } else { b"\x03vorbis".to_vec() };
    comment.extend(vorbis_body(tags));
    if !opus {
        comment.push(1);
    }
    packets[1] = comment;
    let table = crc_table();
    let tmp = temp_path(path);
    let mut w = BufWriter::new(File::create(&tmp)?);
    let mut seq = 0u32;
    for (i, packet) in packets.iter().enumerate() {
        for page in paginate(packet, serial, &mut seq, i == 0) {
            w.write_all(&encode_page(&page, &table))?;
        }
    }
    let shift = seq as i64 - header_pages as i64;
    while let Some(mut p) = read_page(&mut r)? {
        if p.serial == serial {
            p.seq = (p.seq as i64 + shift) as u32;
        }
        w.write_all(&encode_page(&p, &table))?;
    }
    finish(&tmp, path, w)
}

pub(crate) fn base64(b: &[u8]) -> String {
    const A: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut s = String::with_capacity(b.len().div_ceil(3) * 4);
    for c in b.chunks(3) {
        let n = ((c[0] as u32) << 16) | ((*c.get(1).unwrap_or(&0) as u32) << 8) | *c.get(2).unwrap_or(&0) as u32;
        s.push(A[(n >> 18) as usize & 63] as char);
        s.push(A[(n >> 12) as usize & 63] as char);
        s.push(if c.len() > 1 { A[(n >> 6) as usize & 63] as char } else { '=' });
        s.push(if c.len() > 2 { A[n as usize & 63] as char } else { '=' });
    }
    s
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tags() -> TagSet {
        TagSet {
            title: "Song".into(),
            artists: vec!["A".into(), "B".into()],
            album: Some("Album".into()),
            track_number: Some(3),
            isrc: Some("USX".into()),
            cover: Some(Cover { data: vec![0xff, 0xd8, 1, 2, 3], mime: "image/jpeg".into() }),
            ..Default::default()
        }
    }

    fn tmp(name: &str, bytes: &[u8]) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("mono-tags-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join(name);
        std::fs::write(&p, bytes).unwrap();
        p
    }

    #[test]
    fn base64_matches_rfc() {
        assert_eq!(base64(b"f"), "Zg==");
        assert_eq!(base64(b"fo"), "Zm8=");
        assert_eq!(base64(b"foobar"), "Zm9vYmFy");
    }

    #[test]
    fn flac_replaces_tags_and_keeps_audio() {
        let mut f = b"fLaC".to_vec();
        f.extend(flac_block(0, false, &[7u8; 34]));
        f.extend(flac_block(4, false, &vorbis_body_flac(&TagSet { title: "Old".into(), ..Default::default() })));
        f.extend(flac_block(1, true, &[0u8; 10]));
        f.extend(b"AUDIOFRAMES");
        let p = tmp("a.flac", &f);
        assert!(write_tags(&p, &tags()).unwrap());
        let out = std::fs::read(&p).unwrap();
        assert!(out.starts_with(b"fLaC"));
        assert!(out.ends_with(b"AUDIOFRAMES"));
        let s = String::from_utf8_lossy(&out);
        assert!(s.contains("TITLE=Song") && s.contains("ARTIST=A, B") && s.contains("TRACKNUMBER=3"));
        assert!(!s.contains("TITLE=Old"));
        assert_eq!(out[4] & 0x7f, 0);
        assert!(out.windows(4).any(|w| w == b"\x06\x00\x00\x2f"));
    }

    #[test]
    fn mp3_replaces_tags_and_keeps_audio() {
        let audio = b"\xff\xfb\x90\x64AUDIOFRAMES";
        let old = id3(&TagSet { title: "Old".into(), date: Some("2012".into()), ..Default::default() }, &[(*b"TCON", b"\x03Genre".to_vec())]);
        for file in [audio.to_vec(), [&old[..], audio].concat()] {
            let p = tmp("a.mp3", &file);
            assert!(write_tags(&p, &TagSet { track_total: Some(12), date: Some("1993-02-22".into()), ..tags() }).unwrap());
            let out = std::fs::read(&p).unwrap();
            let size = out[6..10].iter().fold(0usize, |a, b| (a << 7) | *b as usize);
            assert_eq!(&out[10 + size..], audio);
            let s = String::from_utf8_lossy(&out);
            assert!(s.contains("Song") && s.contains("A, B") && s.contains("3/12") && s.contains("1993-02-22") && !s.contains("Old"));
        }
        let p = tmp("c.mp3", &[&old[..], audio].concat());
        assert!(write_tags(&p, &tags()).unwrap());
        let out = std::fs::read(&p).unwrap();
        let s = String::from_utf8_lossy(&out);
        assert!(s.contains("Genre") && s.contains("2012") && !s.contains("Old"));
        assert!(!write_tags(&tmp("a.aac", b"\xff\xf1\x50\x80AUDIOFRAMES"), &tags()).unwrap());
        assert!(!write_tags(&tmp("b.aac", &[&old[..], b"\xff\xf1\x50\x80AUDIO"].concat()), &tags()).unwrap());
    }

    #[test]
    fn mp4_inserts_ilst_and_shifts_offsets() {
        let mut stco = vec![0u8; 4];
        stco.extend(1u32.to_be_bytes());
        let ftyp = mp4_box(b"ftyp", b"M4A \0\0\0\0");
        let placeholder = mp4_box(b"moov", &mp4_box(b"trak", &mp4_box(b"mdia", &mp4_box(b"minf", &mp4_box(b"stbl", &mp4_box(b"stco", &[stco.clone(), vec![0; 4]].concat()))))));
        let mdat_at = (ftyp.len() + placeholder.len() + 8) as u32;
        stco.extend(mdat_at.to_be_bytes());
        let moov = mp4_box(b"moov", &mp4_box(b"trak", &mp4_box(b"mdia", &mp4_box(b"minf", &mp4_box(b"stbl", &mp4_box(b"stco", &stco))))));
        let file = [ftyp.clone(), moov, mp4_box(b"mdat", b"SAMPLES")].concat();
        assert_eq!(&file[mdat_at as usize..mdat_at as usize + 7], b"SAMPLES");
        let p = tmp("a.m4a", &file);
        assert!(write_tags(&p, &tags()).unwrap());
        let out = std::fs::read(&p).unwrap();
        let i = out.windows(4).position(|w| w == b"stco").unwrap();
        let off = u32::from_be_bytes(out[i + 12..i + 16].try_into().unwrap()) as usize;
        assert_eq!(&out[off..off + 7], b"SAMPLES");
        assert!(out.windows(4).any(|w| w == b"ilst"));
        assert!(out.windows(4).any(|w| w == b"covr"));
        assert!(out.windows(4).any(|w| w == b"\xa9nam"));
    }

    #[test]
    fn ogg_rewrites_comment_header() {
        let table = crc_table();
        let mut seq = 0;
        let mut file = Vec::new();
        let mut head = b"OpusHead".to_vec();
        head.extend([1u8; 11]);
        let mut old = b"OpusTags".to_vec();
        old.extend(vorbis_body(&TagSet { title: "Old".into(), ..Default::default() }));
        for (i, p) in [head, old].iter().enumerate() {
            for page in paginate(p, 9, &mut seq, i == 0) {
                file.extend(encode_page(&page, &table));
            }
        }
        file.extend(encode_page(&Page { header_type: 4, granule: 960, serial: 9, seq: 2, lacing: vec![5], data: b"AUDIO".to_vec() }, &table));
        let p = tmp("a.opus", &file);
        let mut big = tags();
        big.cover = Some(Cover { data: vec![0xaa; 100_000], mime: "image/jpeg".into() });
        assert!(write_tags(&p, &big).unwrap());
        let mut r = BufReader::new(File::open(&p).unwrap());
        let mut pages = Vec::new();
        while let Some(pg) = read_page(&mut r).unwrap() {
            pages.push(pg);
        }
        assert!(pages.len() > 3);
        assert!(pages.iter().enumerate().all(|(i, pg)| pg.seq == i as u32));
        let last = pages.last().unwrap();
        assert_eq!((last.data.as_slice(), last.granule), (&b"AUDIO"[..], 960));
        let raw = std::fs::read(&p).unwrap();
        let mut r = BufReader::new(&raw[..]);
        let first = read_page(&mut r).unwrap().unwrap();
        assert_eq!(encode_page(&first, &table), raw[..27 + first.lacing.len() + first.data.len()]);
        assert!(String::from_utf8_lossy(&raw).contains("TITLE=Song"));
    }
}
