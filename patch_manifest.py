# -*- coding: utf-8 -*-
"""改写二进制 AndroidManifest.xml 里的字符串。

原本只能做「等长替换」，包名从 com.lzy.appjump 改成 com.lyl.nojump 长度会变，
所以这里正经解一遍 AXML 的字符串池：解码 -> 替换 -> 重新编码 -> 平移后续 chunk。
"""
import struct
import sys

RES_STRING_POOL_TYPE = 0x0001
RES_XML_TYPE = 0x0003
UTF8_FLAG = 0x100


def _u16len(buf, p):
    v = struct.unpack_from("<H", buf, p)[0]
    if v & 0x8000:
        return ((v & 0x7FFF) << 16) | struct.unpack_from("<H", buf, p + 2)[0], p + 4
    return v, p + 2


def _u8len(buf, p):
    v = buf[p]
    if v & 0x80:
        return ((v & 0x7F) << 8) | buf[p + 1], p + 2
    return v, p + 1


def read_pool(buf, off):
    ctype, hsize, size = struct.unpack_from("<HHI", buf, off)
    assert ctype == RES_STRING_POOL_TYPE, "not a string pool"
    count, style_count, flags, strings_start, styles_start = struct.unpack_from("<IIIII", buf, off + 8)
    utf8 = bool(flags & UTF8_FLAG)
    offsets = struct.unpack_from("<%dI" % count, buf, off + 28)
    base = off + strings_start
    out = []
    for o in offsets:
        p = base + o
        if utf8:
            _, p = _u8len(buf, p)            # utf16 长度，读掉不用
            n, p = _u8len(buf, p)
            out.append(buf[p:p + n].decode("utf-8", "replace"))
        else:
            n, p = _u16len(buf, p)
            out.append(buf[p:p + n * 2].decode("utf-16-le", "replace"))
    return out, utf8, size


def build_pool(strs, utf8):
    data = bytearray()
    offsets = []
    for s in strs:
        while len(data) % 4:                 # aapt 会让每条字符串 4 字节对齐
            data.append(0)
        offsets.append(len(data))
        if utf8:
            raw = s.encode("utf-8")
            n16 = len(s.encode("utf-16-le")) // 2
            for v in (n16, len(raw)):
                if v > 0x7F:
                    data += bytes([0x80 | (v >> 8), v & 0xFF])
                else:
                    data.append(v)
            data += raw + b"\x00"
        else:
            raw = s.encode("utf-16-le")
            n = len(raw) // 2
            if n > 0x7FFF:
                data += struct.pack("<HH", 0x8000 | (n >> 16), n & 0xFFFF)
            else:
                data += struct.pack("<H", n)
            data += raw + b"\x00\x00"
    while len(data) % 4:
        data.append(0)
    count = len(strs)
    strings_start = 28 + 4 * count
    while strings_start % 4:
        strings_start += 4
    pad = bytes(strings_start - (28 + 4 * count))
    total = strings_start + len(data)
    head = struct.pack("<HHI", RES_STRING_POOL_TYPE, 28, total)
    head += struct.pack("<IIIII", count, 0, UTF8_FLAG if utf8 else 0, strings_start, 0)
    head += struct.pack("<%dI" % count, *offsets)
    return head + pad + bytes(data)


def patch(manifest, pairs):
    root_type, root_hsize, root_size = struct.unpack_from("<HHI", manifest, 0)
    assert root_type == RES_XML_TYPE
    pool_off = root_hsize
    strs, utf8, pool_size = read_pool(manifest, pool_off)

    changed = 0
    for i, s in enumerate(strs):
        for old, new in pairs:
            if old in s:
                s = s.replace(old, new)
                changed += 1
        strs[i] = s

    new_pool = build_pool(strs, utf8)
    rest = manifest[pool_off + pool_size:]
    body = new_pool + rest
    head = struct.pack("<HHI", RES_XML_TYPE, root_hsize, root_hsize + len(body))
    return head + body, changed


def set_label(manifest, text, ref=0x7F030000):
    """把 android:label 从「引用字符串资源」改成字面量。

    资源表里的字符串改长度要重建整个 arsc，太容易出事；而清单里的属性值本来
    就是池子里的一个索引，塞一条新字符串再让属性指向它就行。
    """
    root_type, root_hsize, _root_size = struct.unpack_from("<HHI", manifest, 0)
    assert root_type == RES_XML_TYPE
    pool_off = root_hsize
    strs, utf8, pool_size = read_pool(manifest, pool_off)

    if text in strs:
        idx = strs.index(text)
    else:
        strs.append(text)
        idx = len(strs) - 1

    new_pool = build_pool(strs, utf8)
    rest_off = pool_off + pool_size
    rest = bytearray(manifest[rest_off:])

    changed = 0
    off = 0
    while off + 8 <= len(rest):
        ctype, _hsize, csize = struct.unpack_from("<HHI", rest, off)
        if csize <= 0:
            break
        if ctype == 0x0102:                       # START_TAG
            attr_start, attr_size, attr_count = struct.unpack_from("<HHH", rest, off + 24)
            if attr_size < 20:
                attr_size = 20
            for i in range(attr_count):
                a = off + 16 + attr_start + i * attr_size
                if a + 20 > len(rest):
                    break
                name_idx = struct.unpack_from("<I", rest, a + 4)[0]
                if strs[name_idx] != "label":
                    continue
                dtype = rest[a + 15]
                data = struct.unpack_from("<I", rest, a + 16)[0]
                # 只改指向应用名那条资源的 label，别的（比如单独起的页面名）不动
                if dtype != 0x01 or data != ref:
                    continue
                struct.pack_into("<I", rest, a + 8, idx)   # rawValue
                rest[a + 15] = 0x03                        # TYPE_STRING
                struct.pack_into("<I", rest, a + 16, idx)
                changed += 1
        off += csize

    body = new_pool + bytes(rest)
    head = struct.pack("<HHI", RES_XML_TYPE, root_hsize, root_hsize + len(body))
    return head + body, changed


START_TAG = 0x0102
END_TAG = 0x0103


def _iter_chunks(rest):
    off = 0
    while off + 8 <= len(rest):
        ctype, _hsize, csize = struct.unpack_from("<HHI", rest, off)
        if csize <= 0:
            break
        yield off, ctype, csize
        off += csize


def _find_element(rest, strs, tag):
    """返回 (start, end) —— start 是 START_TAG 起点，end 是配对 END_TAG 的结束位置。"""
    for off, ctype, csize in _iter_chunks(rest):
        if ctype != START_TAG:
            continue
        name_idx = struct.unpack_from("<I", rest, off + 20)[0]
        if strs[name_idx] != tag:
            continue
        for j, t2, s2 in _iter_chunks(rest[off + csize:]):
            if t2 == END_TAG:
                return off, off + csize + j + s2
            if t2 == START_TAG:
                break        # 不是叶子节点，不按这套克隆
    return None


def add_permission(manifest, perm):
    """在清单里再挂一条 uses-permission。

    AXML 没有「新增节点」的接口，做法是把已有的 <uses-permission> 整段字节
    （START_TAG + END_TAG）克隆一份，只把 android:name 属性的字符串索引换成新权限，
    插到原节点后面。所有引用都是池子索引、没有绝对偏移，所以只要更新根 chunk 的
    size 就行。
    """
    root_type, root_hsize, _root_size = struct.unpack_from("<HHI", manifest, 0)
    assert root_type == RES_XML_TYPE
    pool_off = root_hsize
    strs, utf8, pool_size = read_pool(manifest, pool_off)

    if perm in strs:
        return manifest, 0

    idx = len(strs)
    strs.append(perm)

    rest_off = pool_off + pool_size
    rest = bytearray(manifest[rest_off:])

    span = _find_element(rest, strs, "uses-permission")
    if not span:
        return manifest, 0
    start, end = span
    node = bytearray(rest[start:end])

    attr_start, attr_size, attr_count = struct.unpack_from("<HHH", node, 24)
    if attr_size < 20:
        attr_size = 20
    for i in range(attr_count):
        a = 16 + attr_start + i * attr_size
        if a + 20 > len(node):
            break
        if strs[struct.unpack_from("<I", node, a + 4)[0]] != "name":
            continue
        struct.pack_into("<I", node, a + 8, idx)    # rawValue
        node[a + 15] = 0x03                         # TYPE_STRING
        struct.pack_into("<I", node, a + 16, idx)   # data
        break

    out = bytes(rest[:end]) + bytes(node) + bytes(rest[end:])
    new_pool = build_pool(strs, utf8)
    body = new_pool + out
    head = struct.pack("<HHI", RES_XML_TYPE, root_hsize, root_hsize + len(body))
    return head + body, 1


def add_meta_data(manifest, name, value, clone_after="xposedsharedprefs"):
    """在 <application> 里再加一条 <meta-data>。

    LSPosed 的「推荐作用域」就是靠它：meta-data 名叫 xposedscope，
    值是分号分隔的包名（系统框架是 android），管理器在启用模块时会自动勾上。

    AXML 没有「新建节点」这回事，做法和 add_permission 一样：克隆一个已有的
    叶子 <meta-data>，把 name / value 两个属性指向池子里新加的字符串。
    两个属性都是字符串，所以 typedValue 一并改成 TYPE_STRING。
    """
    root_type, root_hsize, _root_size = struct.unpack_from("<HHI", manifest, 0)
    assert root_type == RES_XML_TYPE
    pool_off = root_hsize
    strs, utf8, pool_size = read_pool(manifest, pool_off)

    if name in strs:                       # 重打包幂等：已经加过就不再套一层
        return manifest, 0

    name_idx = len(strs)
    strs.append(name)
    value_idx = len(strs)
    strs.append(value)

    rest_off = pool_off + pool_size
    rest = bytearray(manifest[rest_off:])

    first = None
    chosen = None
    for off, ctype, csize in _iter_chunks(rest):
        if ctype != START_TAG:
            continue
        if strs[struct.unpack_from("<I", rest, off + 20)[0]] != "meta-data":
            continue
        stop = None
        for j, t2, s2 in _iter_chunks(rest[off + csize:]):
            if t2 == END_TAG:
                stop = off + csize + j + s2
                break
            if t2 == START_TAG:            # 不是叶子节点，不按这套克隆
                break
        if stop is None:
            continue
        if first is None:
            first = (off, stop)
        attr_start, attr_size, attr_count = struct.unpack_from("<HHH", rest, off + 24)
        if attr_size < 20:
            attr_size = 20
        for i in range(attr_count):
            a = off + 16 + attr_start + i * attr_size
            if a + 20 > len(rest):
                break
            if strs[struct.unpack_from("<I", rest, a + 4)[0]] != "name":
                continue
            raw = struct.unpack_from("<I", rest, a + 8)[0]
            if rest[a + 15] == 0x03 and raw < len(strs) and strs[raw] == clone_after:
                chosen = (off, stop)
            break
        if chosen:
            break

    span = chosen or first
    if not span:
        return manifest, 0
    start, end = span
    node = bytearray(rest[start:end])

    attr_start, attr_size, attr_count = struct.unpack_from("<HHH", node, 24)
    if attr_size < 20:
        attr_size = 20
    hits = 0
    for i in range(attr_count):
        a = 16 + attr_start + i * attr_size
        if a + 20 > len(node):
            break
        nm = strs[struct.unpack_from("<I", node, a + 4)[0]]
        if nm == "name":
            struct.pack_into("<I", node, a + 8, name_idx)
            node[a + 15] = 0x03
            struct.pack_into("<I", node, a + 16, name_idx)
            hits += 1
        elif nm == "value":
            struct.pack_into("<I", node, a + 8, value_idx)
            node[a + 15] = 0x03
            struct.pack_into("<I", node, a + 16, value_idx)
            hits += 1
    if hits < 2:                            # 克隆源没有 value 属性，宁可失败也不写坏
        return manifest, 0

    out = bytes(rest[:end]) + bytes(node) + bytes(rest[end:])
    new_pool = build_pool(strs, utf8)
    body = new_pool + out
    head = struct.pack("<HHI", RES_XML_TYPE, root_hsize, root_hsize + len(body))
    return head + body, 1


def version_code(name):
    """1.7.9 -> 10709，保证每次发版单调递增"""
    parts = [int(x) for x in name.split(".")]
    while len(parts) < 3:
        parts.append(0)
    return parts[0] * 10000 + parts[1] * 100 + parts[2]


def set_version_code(manifest, code):
    """清单里的 versionCode 是整型属性，直接改 typedValue，不走字符串池。"""
    root_type, root_hsize, _root_size = struct.unpack_from("<HHI", manifest, 0)
    assert root_type == RES_XML_TYPE
    pool_off = root_hsize
    strs, _utf8, pool_size = read_pool(manifest, pool_off)

    rest_off = pool_off + pool_size
    rest = bytearray(manifest[rest_off:])

    for off, ctype, csize in _iter_chunks(rest):
        if ctype != START_TAG:
            continue
        if strs[struct.unpack_from("<I", rest, off + 20)[0]] != "manifest":
            continue
        attr_start, attr_size, attr_count = struct.unpack_from("<HHH", rest, off + 24)
        if attr_size < 20:
            attr_size = 20
        for i in range(attr_count):
            a = off + 16 + attr_start + i * attr_size
            if a + 20 > len(rest):
                break
            if strs[struct.unpack_from("<I", rest, a + 4)[0]] != "versionCode":
                continue
            rest[a + 15] = 0x10                     # TYPE_INT_DEC
            struct.pack_into("<I", rest, a + 16, code)
            body = build_pool(strs, _utf8) + bytes(rest)
            head = struct.pack("<HHI", RES_XML_TYPE, root_hsize, root_hsize + len(body))
            return head + body, code
    return manifest, 0


if __name__ == "__main__":
    src, dst, pairs = sys.argv[1], sys.argv[2], sys.argv[3:]
    data = open(src, "rb").read()
    kv = [(pairs[i].encode("utf-8").decode("unicode_escape"), pairs[i + 1].encode("utf-8").decode("unicode_escape"))
          for i in range(0, len(pairs), 2)]
    out, n = patch(data, kv)
    open(dst, "wb").write(out)
    print("manifest patched: %d strings, %d -> %d bytes" % (n, len(data), len(out)))
