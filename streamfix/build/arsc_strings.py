"""Read and rewrite the global string pool of a compiled resources.arsc.

Only string values change; the resource ids, entries and styles stay where they are, so every
reference into the pool (by index) still points at the same string.
"""
import struct

RES_TABLE_TYPE, RES_STRING_POOL_TYPE = 0x0002, 0x0001
UTF8_FLAG = 1 << 8


def _len8(b, o):
    n = b[o]
    if n & 0x80:
        return ((n & 0x7F) << 8) | b[o + 1], o + 2
    return n, o + 1


def _len16(b, o):
    n = struct.unpack_from("<H", b, o)[0]
    if n & 0x8000:
        return ((n & 0x7FFF) << 16) | struct.unpack_from("<H", b, o + 2)[0], o + 4
    return n, o + 2


def _enc8(n):
    if n > 0x7FFF:
        raise ValueError("string too long for UTF-8 pool")
    return bytes([0x80 | (n >> 8), n & 0xFF]) if n > 0x7F else bytes([n])


def _enc16(n):
    if n > 0x7FFF:
        return struct.pack("<HH", 0x8000 | (n >> 16), n & 0xFFFF)
    return struct.pack("<H", n)


def parse(data):
    """Return (pool_offset, header_fields, strings, style_bytes) for the table's global pool."""
    t_type, t_hsize, t_size = struct.unpack_from("<HHI", data, 0)
    assert t_type == RES_TABLE_TYPE and t_size == len(data)
    p = t_hsize
    p_type, p_hsize, p_size, count, style_count, flags, s_start, st_start = struct.unpack_from("<HHIIIIII", data, p)
    assert p_type == RES_STRING_POOL_TYPE
    offs = struct.unpack_from("<%dI" % count, data, p + p_hsize)
    style_offs = struct.unpack_from("<%dI" % style_count, data, p + p_hsize + 4 * count)
    utf8 = bool(flags & UTF8_FLAG)
    base = p + s_start
    strings = []
    for o in offs:
        q = base + o
        if utf8:
            _, q = _len8(data, q)  # length in UTF-16 units
            n, q = _len8(data, q)  # length in bytes
            strings.append(data[q:q + n].decode("utf-8", "surrogatepass"))
        else:
            n, q = _len16(data, q)
            strings.append(data[q:q + 2 * n].decode("utf-16-le", "surrogatepass"))
    styles = data[p + st_start:p + p_size] if style_count else b""
    return p, dict(hsize=p_hsize, size=p_size, flags=flags, style_offs=style_offs), strings, styles


def rebuild(data, strings):
    """Return data with the global pool's strings replaced by `strings` (same count and order)."""
    p, h, old, styles = parse(data)
    assert len(strings) == len(old)
    utf8 = bool(h["flags"] & UTF8_FLAG)
    body, offs = bytearray(), []
    for s in strings:
        offs.append(len(body))
        if utf8:
            raw = s.encode("utf-8", "surrogatepass")
            body += _enc8(len(s.encode("utf-16-le", "surrogatepass")) // 2) + _enc8(len(raw)) + raw + b"\0"
        else:
            raw = s.encode("utf-16-le", "surrogatepass")
            body += _enc16(len(raw) // 2) + raw + b"\0\0"
    while len(body) % 4:
        body += b"\0"
    count, style_count = len(strings), len(h["style_offs"])
    s_start = h["hsize"] + 4 * count + 4 * style_count
    st_start = s_start + len(body) if style_count else 0
    size = s_start + len(body) + len(styles)
    head = data[p:p + h["hsize"]]
    head = head[:4] + struct.pack("<IIIIII", size, count, style_count, h["flags"], s_start, st_start) + head[28:]
    pool = head + struct.pack("<%dI" % count, *offs) + struct.pack("<%dI" % style_count, *h["style_offs"]) \
        + bytes(body) + styles
    assert len(pool) == size
    out = bytearray(data[:p]) + pool + data[p + h["size"]:]
    struct.pack_into("<I", out, 4, len(out))
    return bytes(out)
