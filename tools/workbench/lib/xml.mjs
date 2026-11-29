// Small XML helpers. The workbench only reads XML the service itself wrote (pain.001, pain.014), so a
// tolerant regex reader is enough; it is not a general XML parser and never resolves entities.

export const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

/** Text of the first <tag> inside xml, or null. */
export function first(xml, tag) {
  const m = new RegExp(`<${tag}(?:\\s[^>]*)?>([\\s\\S]*?)</${tag}>`).exec(xml);
  return m ? m[1].trim() : null;
}

/** Inner XML of every <tag> element (non-nested). */
export function all(xml, tag) {
  const out = [];
  const re = new RegExp(`<${tag}(?:\\s[^>]*)?>([\\s\\S]*?)</${tag}>`, 'g');
  let m;
  while ((m = re.exec(xml))) out.push(m[1]);
  return out;
}

export function attr(xml, tag, name) {
  const m = new RegExp(`<${tag}\\s[^>]*${name}="([^"]*)"`).exec(xml);
  return m ? m[1] : null;
}
