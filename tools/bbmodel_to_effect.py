#!/usr/bin/env python3
"""把 Blockbench 的 .bbmodel 转成 mod 运行时可读的 JSON（几何 + 动画），并抽出内嵌贴图。

用法
----
    # 转换（写出 json + png）
    python tools/bbmodel_to_effect.py <model.bbmodel> \
        --json    src/main/resources/assets/<modid>/entity/explosion_ritual.json \
        --texture src/main/resources/assets/<modid>/textures/entity/crimson_explosion.png

    # 自检：按动画时间渲染几张预览图，确认面朝向 / UV 没翻
    python tools/bbmodel_to_effect.py <model.bbmodel> --preview out_dir --times 2 8 10.3

输出 JSON 结构
-------------
    {
      "texture": "textures/entity/crimson_explosion.png",
      "bones": [ {"name":..., "pivot":[x,y,z], "faces":[{"p":[12 floats],"uv":[8 floats],"n":[3 floats]}]} ],
      "animation": {"length": 12.0, "bones": {"<bone>": {"rotation":[[t,x,y,z],...], "scale":[...], "position":[...]}}}
    }

坐标单位仍然是 bbmodel 的「1 格 = 16 单位」，缩放交给渲染器；
面一律烘焙成 4 顶点（三角面复制末顶点），UV 归一化到 0~1。
元素自身的 rotation 在转换时直接烘进顶点，运行时只需要处理骨骼动画。
"""

import argparse
import base64
import json
import math
import os
import sys
from typing import List, Dict, Tuple

Vec3 = Tuple[float, float, float]


# ---------------------------------------------------------------- 基础数学

def mat_identity():
    return [1.0, 0, 0, 0,
            0, 1.0, 0, 0,
            0, 0, 1.0, 0,
            0, 0, 0, 1.0]


def mat_mul(a, b):
    """4x4 行主序矩阵相乘（a·b）。"""
    out = [0.0] * 16
    for i in range(4):
        for j in range(4):
            out[i * 4 + j] = sum(a[i * 4 + k] * b[k * 4 + j] for k in range(4))
    return out


def mat_translate(x, y, z):
    m = mat_identity()
    m[3], m[7], m[11] = x, y, z
    return m


def mat_scale(x, y, z):
    m = mat_identity()
    m[0], m[5], m[10] = x, y, z
    return m


def mat_rot_x(deg):
    r = math.radians(deg)
    c, s = math.cos(r), math.sin(r)
    m = mat_identity()
    m[5], m[6], m[9], m[10] = c, -s, s, c
    return m


def mat_rot_y(deg):
    r = math.radians(deg)
    c, s = math.cos(r), math.sin(r)
    m = mat_identity()
    m[0], m[2], m[8], m[10] = c, s, -s, c
    return m


def mat_rot_z(deg):
    r = math.radians(deg)
    c, s = math.cos(r), math.sin(r)
    m = mat_identity()
    m[0], m[1], m[4], m[5] = c, -s, s, c
    return m


def mat_apply(m, v) -> Vec3:
    x, y, z = v
    return (
        m[0] * x + m[1] * y + m[2] * z + m[3],
        m[4] * x + m[5] * y + m[6] * z + m[7],
        m[8] * x + m[9] * y + m[10] * z + m[11],
    )


def euler_matrix(rot) -> list:
    """bbmodel 的欧拉角（度）：先 X、再 Y、最后 Z（M = Rz·Ry·Rx）。"""
    rx, ry, rz = rot
    return mat_mul(mat_rot_z(rz), mat_mul(mat_rot_y(ry), mat_rot_x(rx)))


# ---------------------------------------------------------------- 蓝图解析

CUBE_FACES = {
    # 面名: (法线, [(u角, v角) -> 顶点下标])
    # 顶点下标: 0=(x1,y1,z1) 1=(x2,y1,z1) 2=(x1,y2,z1) 3=(x2,y2,z1)
    #           4=(x1,y1,z2) 5=(x2,y1,z2) 6=(x1,y2,z2) 7=(x2,y2,z2)
    # 顺序: 左上(u1,v1) 右上(u2,v1) 右下(u2,v2) 左下(u1,v2)，从面外侧看
    "north": ((0, 0, -1), (3, 2, 0, 1)),   # -Z，看过去 +X 朝左
    "south": ((0, 0, 1), (4, 5, 7, 6)),    # +Z
    "east":  ((1, 0, 0), (7, 5, 1, 3)),    # +X
    "west":  ((-1, 0, 0), (4, 6, 2, 0)),   # -X
    "up":    ((0, 1, 0), (2, 3, 7, 6)),    # +Y
    "down":  ((0, -1, 0), (4, 5, 1, 0)),   # -Y
}


def cube_corners(frm, to) -> List[Vec3]:
    x1, y1, z1 = frm
    x2, y2, z2 = to
    return [
        (x1, y1, z1), (x2, y1, z1), (x1, y2, z1), (x2, y2, z1),
        (x1, y1, z2), (x2, y1, z2), (x1, y2, z2), (x2, y2, z2),
    ]


def normal_of(p0, p1, p2) -> Vec3:
    ax, ay, az = p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]
    bx, by, bz = p2[0] - p0[0], p2[1] - p0[1], p2[2] - p0[2]
    nx, ny, nz = ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx
    ln = math.sqrt(nx * nx + ny * ny + nz * nz)
    if ln < 1e-9:
        return (0.0, 1.0, 0.0)
    return (nx / ln, ny / ln, nz / ln)


def element_faces(el, tex_size) -> List[dict]:
    faces = []
    rot = el.get("rotation") or [0, 0, 0]
    origin = el.get("origin") or [0, 0, 0]
    bake = None
    if any(abs(v) > 1e-6 for v in rot):
        bake = (euler_matrix(rot), origin)

    def place(p):
        if bake is None:
            return p
        m, o = bake
        local = (p[0] - o[0], p[1] - o[1], p[2] - o[2])
        out = mat_apply(m, local)
        return (out[0] + o[0], out[1] + o[1], out[2] + o[2])

    if el.get("type", "cube") == "cube":
        corners = cube_corners(el["from"], el["to"])
        for name, (normal, order) in CUBE_FACES.items():
            face = el["faces"].get(name)
            if face is None or face.get("texture") is None:
                continue
            uvs = face["uv"]
            u1, v1, u2, v2 = uvs[0], uvs[1], uvs[2], uvs[3]
            uv_corners = [(u1, v1), (u2, v1), (u2, v2), (u1, v2)]
            pts = [place(corners[i]) for i in order]
            faces.append(make_face(pts, uv_corners, tex_size, normal))
    else:
        verts = el["vertices"]
        # mesh 元素的顶点是相对 element origin 存的（cube 的 from/to 才是绝对坐标）
        origin = el.get("origin") or [0, 0, 0]
        for face in el["faces"].values():
            if face.get("texture") is None:
                continue
            names = face.get("vertices")
            if not names:
                continue
            uv_map = face["uv"]
            pts = [place(tuple(verts[n][i] + origin[i] for i in range(3))) for n in names]
            uv_corners = [tuple(uv_map[n]) for n in names]
            faces.append(make_face(pts, uv_corners, tex_size, None))
    return faces


def make_face(pts, uv_corners, tex_size, normal) -> dict:
    pts = list(pts)
    uv_corners = list(uv_corners)
    if len(pts) == 3:            # 三角面补齐成四边形，渲染端一律按 4 顶点画
        pts.append(pts[-1])
        uv_corners.append(uv_corners[-1])
    if len(pts) > 4:             # n-gon 简单扇形三角化后展开成两个四边形太麻烦，这里直接截断
        pts = pts[:4]
        uv_corners = uv_corners[:4]
    if normal is None:
        normal = normal_of(pts[0], pts[1], pts[2])
    tw, th = tex_size
    out_p, out_uv = [], []
    for p in pts:
        out_p += [round(p[0], 4), round(p[1], 4), round(p[2], 4)]
    for u, v in uv_corners:
        out_uv += [round(u / tw, 5), round(v / th, 5)]
    return {
        "p": out_p,
        "uv": out_uv,
        "n": [round(c, 3) for c in normal],
    }


def collect_elements(node, out):
    for child in node.get("children", []):
        if isinstance(child, str):
            out.append(child)
        else:
            collect_elements(child, out)
    return out


def parse_bones(d) -> List[dict]:
    tex_size = (d["resolution"]["width"], d["resolution"]["height"])
    elements = {e["uuid"]: e for e in d.get("elements", [])}
    bones = []
    for item in d.get("outliner", []):
        if not isinstance(item, dict):
            continue
        uuids = collect_elements(item, [])
        faces = []
        for u in uuids:
            el = elements.get(u)
            if el is not None:
                faces += element_faces(el, tex_size)
        bones.append({
            "name": item.get("name") or "bone",
            "pivot": [float(v) for v in item.get("origin", [0, 0, 0])],
            "faces": faces,
        })
    return bones


def parse_animation(d) -> dict:
    src = (d.get("animations") or [None])[0]
    if src is None:
        return {"length": 0.0, "bones": {}}
    bone_channels: Dict[str, dict] = {}
    for animator in src.get("animators", {}).values():
        name = animator.get("name")
        if not name:
            continue
        channels = bone_channels.setdefault(name, {})
        for kf in animator.get("keyframes", []):
            channel = kf.get("channel")
            if channel not in ("rotation", "position", "scale"):
                continue
            key = channels.setdefault(channel, [])
            for point in kf["data_points"]:
                key.append([
                    round(float(kf["time"]), 4),
                    round(float(point.get("x", 0)), 5),
                    round(float(point.get("y", 0)), 5),
                    round(float(point.get("z", 0)), 5),
                ])
    for channels in bone_channels.values():
        for key in channels.values():
            key.sort(key=lambda k: k[0])
    return {"length": float(src.get("length", 0.0)), "bones": bone_channels}


# ---------------------------------------------------------------- 贴图

def extract_texture(d, out_path):
    tex = d["textures"][0]
    src = tex.get("source", "")
    if not src.startswith("data:"):
        raise SystemExit("贴图不是内嵌 base64，无法自动导出: " + src[:40])
    raw = base64.b64decode(src.split(",", 1)[1])
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(raw)
    return tex


# ---------------------------------------------------------------- 自检预览

def load_png_rgba(path):
    try:
        from PIL import Image
    except ImportError:
        raise SystemExit("预览需要 Pillow：pip install pillow")
    im = Image.open(path).convert("RGBA")
    w, h = im.size
    px = im.load()
    return w, h, [[px[x, y] for x in range(w)] for y in range(h)]


def sample(w, h, px, u, v):
    # 和 MC 一致：纹理坐标 (0,0) 在左上
    x = min(w - 1, max(0, int(u * w)))
    y = min(h - 1, max(0, int(v * h)))
    return px[y][x]


def anim_value(anim, bone, channel, t, default):
    keys = anim["bones"].get(bone, {}).get(channel)
    if not keys:
        return default
    if t <= keys[0][0]:
        return tuple(keys[0][1:])
    if t >= keys[-1][0]:
        return tuple(keys[-1][1:])
    for i in range(len(keys) - 1):
        t0, t1 = keys[i][0], keys[i + 1][0]
        if t0 <= t <= t1:
            f = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
            a, b = keys[i][1:], keys[i + 1][1:]
            return tuple(a[j] + (b[j] - a[j]) * f for j in range(3))
    return default


def bone_matrix(anim, bone_name, pivot, t):
    px, py, pz = pivot
    tx, ty, tz = anim_value(anim, bone_name, "position", t, (0, 0, 0))
    rx, ry, rz = anim_value(anim, bone_name, "rotation", t, (0, 0, 0))
    sx, sy, sz = anim_value(anim, bone_name, "scale", t, (1, 1, 1))
    m = mat_translate(px + tx, py + ty, pz + tz)
    m = mat_mul(m, euler_matrix((rx, ry, rz)))
    m = mat_mul(m, mat_scale(sx, sy, sz))
    m = mat_mul(m, mat_translate(-px, -py, -pz))
    return m


def look_at(eye, target, up=(0, 1, 0)):
    fx, fy, fz = (target[0] - eye[0], target[1] - eye[1], target[2] - eye[2])
    fl = math.sqrt(fx * fx + fy * fy + fz * fz)
    fx, fy, fz = fx / fl, fy / fl, fz / fl
    ux, uy, uz = up
    sx = fy * uz - fz * uy
    sy = fz * ux - fx * uz
    sz = fx * uy - fy * ux
    sl = math.sqrt(sx * sx + sy * sy + sz * sz) or 1.0
    sx, sy, sz = sx / sl, sy / sl, sz / sl
    ux2 = sy * fz - sz * fy
    uy2 = sz * fx - sx * fz
    uz2 = sx * fy - sy * fx
    return [
        sx, sy, sz, -(sx * eye[0] + sy * eye[1] + sz * eye[2]),
        ux2, uy2, uz2, -(ux2 * eye[0] + uy2 * eye[1] + uz2 * eye[2]),
        -fx, -fy, -fz, (fx * eye[0] + fy * eye[1] + fz * eye[2]),
        0, 0, 0, 1,
    ]


def render_preview(bones, anim, tex_path, time_s, out_path, size=560,
                   dist=150.0, height=110.0, target_y=26.0, fov_deg=48.0):
    w, h, px = load_png_rgba(tex_path)
    zbuf = [[1e9] * size for _ in range(size)]
    color = [[(0, 0, 0, 0)] * size for _ in range(size)]

    # 相机：斜前上方，看向模型中心
    eye = (dist * math.sin(math.radians(35)), height, dist * math.cos(math.radians(35)))
    view = look_at(eye, (0, target_y, 0))
    fov = math.radians(fov_deg)
    aspect = 1.0
    near = 1.0

    def project(p):
        x, y, z = p
        vx = view[0] * x + view[1] * y + view[2] * z + view[3]
        vy = view[4] * x + view[5] * y + view[6] * z + view[7]
        vz = view[8] * x + view[9] * y + view[10] * z + view[11]
        depth = -vz
        if depth < near:
            return None
        f = 1.0 / math.tan(fov * 0.5)
        sx = (vx * f / aspect) / depth
        sy = (vy * f) / depth
        return ((sx + 1) * 0.5 * size, (1 - sy) * 0.5 * size, depth)

    for bone in bones:
        m = bone_matrix(anim, bone["name"], bone["pivot"], time_s)
        for face in bone["faces"]:
            pts = [mat_apply(m, tuple(face["p"][i:i + 3])) for i in range(0, 12, 3)]
            uvs = [(face["uv"][i], face["uv"][i + 1]) for i in range(0, 8, 2)]
            sp = [project(p) for p in pts]
            if any(p is None for p in sp):
                continue
            # 拆两个三角形做 z-buffer
            for tri in ((0, 1, 2), (0, 2, 3)):
                raster_tri(sp, uvs, tri, w, h, px, color, zbuf, size)

    out_alpha = [[color[y][x] for x in range(size)] for y in range(size)]
    from PIL import Image
    im = Image.new("RGBA", (size, size), (16, 18, 24, 255))
    pim = im.load()
    for y in range(size):
        for x in range(size):
            r, g, b, a = out_alpha[y][x]
            if a > 0:
                pim[x, y] = (r, g, b, 255)
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    im.save(out_path)
    print("preview ->", out_path, "t=%.2fs" % time_s)


def raster_tri(sp, uvs, tri, tw, th, tex, color, zbuf, size):
    (x0, y0, d0), (x1, y1, d1), (x2, y2, d2) = [sp[i] for i in tri]
    minx, maxx = int(max(0, min(x0, x1, x2))), int(min(size - 1, max(x0, x1, x2)))
    miny, maxy = int(max(0, min(y0, y1, y2))), int(min(size - 1, max(y0, y1, y2)))
    den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
    if abs(den) < 1e-9:
        return
    for py in range(miny, maxy + 1):
        for pxx in range(minx, maxx + 1):
            w0 = ((y1 - y2) * (pxx - x2) + (x2 - x1) * (py - y2)) / den
            w1 = ((y2 - y0) * (pxx - x2) + (x0 - x2) * (py - y2)) / den
            w2 = 1 - w0 - w1
            if w0 < -1e-6 or w1 < -1e-6 or w2 < -1e-6:
                continue
            depth = w0 * d0 + w1 * d1 + w2 * d2
            if depth >= zbuf[py][pxx]:
                continue
            u = sum(w * uvs[i][0] for w, i in zip((w0, w1, w2), tri))
            v = sum(w * uvs[i][1] for w, i in zip((w0, w1, w2), tri))
            r, g, b, a = sample(tw, th, tex, u, v)
            if a < 128:
                continue
            zbuf[py][pxx] = depth
            color[py][pxx] = (r, g, b, a)


# ---------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("model")
    ap.add_argument("--json")
    ap.add_argument("--texture")
    ap.add_argument("--preview")
    ap.add_argument("--times", nargs="*", type=float, default=[2.0, 8.0, 10.3, 11.0])
    args = ap.parse_args()

    with open(args.model, encoding="utf-8") as f:
        d = json.load(f)

    bones = parse_bones(d)
    anim = parse_animation(d)
    tex = d["textures"][0]
    tex_size = (d["resolution"]["width"], d["resolution"]["height"])

    print("bones:", [(b["name"], len(b["faces"])) for b in bones])
    print("anim:", anim["length"], "s,", len(anim["bones"]), "bones")

    if args.texture:
        extract_texture(d, args.texture)
        print("texture ->", args.texture)

    if args.json:
        rel_tex = os.path.basename(args.texture) if args.texture else "crimson_explosion.png"
        out = {
            "texture": rel_tex,
            "textureSize": [tex_size[0], tex_size[1]],
            "animation": anim,
            "bones": bones,
        }
        os.makedirs(os.path.dirname(os.path.abspath(args.json)), exist_ok=True)
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump(out, f, separators=(",", ":"))
        print("json ->", args.json, "%.1f KB" % (os.path.getsize(args.json) / 1024))

    if args.preview:
        for t in args.times:
            render_preview(bones, anim, args.texture or _tmp_texture(d),
                           t, os.path.join(args.preview, "t%05.2f.png" % t))


def _tmp_texture(d):
    import tempfile
    path = os.path.join(tempfile.mkdtemp(), "preview_tex.png")
    extract_texture(d, path)
    return path


if __name__ == "__main__":
    main()
