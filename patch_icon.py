# -*- coding: utf-8 -*-
"""改写启动图标 res/r2.xml（矢量图）。

图标是一个 108x108 的 vector：底、盾牌、盾牌里的图形，各一条 path。
这里复用 patch_manifest 的字符串池读写：把三条 pathData 换掉，
再把三个 fillColor 的整数颜色改掉，其它结构（viewport、属性顺序）一个字都不动。
"""
import struct
import sys

from patch_manifest import build_pool, read_pool

RES_XML_TYPE = 0x0003
RES_XML_START_ELEMENT_TYPE = 0x0102
ATTR_SIZE = 20
TYPE_INT_COLOR_ARGB8 = 0x1C
TYPE_REFERENCE = 0x01


def _walk_attrs(buf):
    """逐个 START_TAG 的属性，产出 (chunk_off, attr_off, name_idx)。"""
    off = 0
    while off + 8 <= len(buf):
        ctype, _hsize, csize = struct.unpack_from("<HHI", buf, off)
        if csize <= 0:
            break
        if ctype == RES_XML_START_ELEMENT_TYPE:
            attr_start, attr_size, attr_count = struct.unpack_from("<HHH", buf, off + 24)
            if attr_size < ATTR_SIZE:
                attr_size = ATTR_SIZE
            for i in range(attr_count):
                a = off + 16 + attr_start + i * attr_size
                if a + ATTR_SIZE > len(buf):
                    break
                yield off, a, struct.unpack_from("<I", buf, a + 4)[0]
        off += csize


def patch_icon(data, paths, colors):
    root_type, root_hsize, _root_size = struct.unpack_from("<HHI", data, 0)
    assert root_type == RES_XML_TYPE
    pool_off = root_hsize
    strs, utf8, pool_size = read_pool(data, pool_off)

    # 1) 换 pathData：原来的三条按「底 / 盾牌 / 盾内图形」的顺序出现在池子里
    path_idx = [i for i, s in enumerate(strs) if s.startswith("M") and ("h108v108" in s or "Z" in s)]
    done = 0
    for i in path_idx:
        s = strs[i]
        if "h108v108" in s:
            strs[i] = paths[0]
            done += 1
        elif s.startswith("M54,20"):
            strs[i] = paths[1]
            done += 1
        elif s.startswith("M42,54"):
            strs[i] = paths[2]
            done += 1
    assert done == 3, "没找到三条 pathData，只换了 %d 条" % done

    new_pool = build_pool(strs, utf8)
    rest_off = pool_off + pool_size
    rest = bytearray(data[rest_off:])

    # 2) 换 fillColor：按出现顺序对应 底 / 盾牌 / 盾内图形
    #    值可以写 ARGB 整数，也可以写 "ref:0x0106003a" 引用系统资源
    #    （莫奈取色就是引用 @android:color/system_accent1_* 让系统按壁纸给色）
    order = 0
    for _elem, a, name_idx in _walk_attrs(rest):
        if strs[name_idx] != "fillColor":
            continue
        if order >= len(colors):
            break
        struct.pack_into("<I", rest, a + 8, 0xFFFFFFFF)  # rawValue：没有原始字符串（0 会指向池里的第一条）
        rest[a + 12] = 8                                # typedValue.size
        rest[a + 14] = 0                                # res0
        value = colors[order]
        if isinstance(value, str) and value.startswith("ref:"):
            rest[a + 15] = TYPE_REFERENCE
            struct.pack_into("<I", rest, a + 16, int(value[4:], 16))
        else:
            rest[a + 15] = TYPE_INT_COLOR_ARGB8
            struct.pack_into("<I", rest, a + 16, value & 0xFFFFFFFF)
        order += 1
    assert order == len(colors), "fillColor 只改了 %d 个" % order

    body = new_pool + bytes(rest)
    head = struct.pack("<HHI", RES_XML_TYPE, root_hsize, root_hsize + len(body))
    return head + body


if __name__ == "__main__":
    src, dst = sys.argv[1], sys.argv[2]
    raw = open(src, "rb").read()
    out = patch_icon(
        raw,
        ["M0,0h108v108h-108z",
         "M54,17L82,28V52C82,72 69,86 54,92C39,86 26,72 26,52V28L54,17Z",
         "M43.6,74.7L71.6,36.7L64.4,31.3L36.4,69.3Z"],
        [0xFF0E3B33, 0xFFEAF7F2, 0xFFE5484D],
    )
    open(dst, "wb").write(out)
    print("icon patched: %d -> %d bytes" % (len(raw), len(out)))
