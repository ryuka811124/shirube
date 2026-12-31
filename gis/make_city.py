"""Makes the invented city of Shiohama: terrain, water, roads, buildings, districts and facilities.

Everything here is computed; no real map or hazard data is used. The city lies in the open Pacific
(33.5 N, 142.0 E), so nothing on the map can be mistaken for a real place. The same seed always
gives the same city.

  python3 make_city.py OUT_DIR   ->  dem.tif, flood_l1.tif, flood_l2.tif, quake.tif, zone.tif, city.gpkg
"""

import math
import os
import random
import sys
from collections import defaultdict, deque

import numpy as np
from osgeo import gdal, ogr, osr

gdal.UseExceptions()
ogr.UseExceptions()

W, H, CELL = 9000, 7000, 10
E0, N0 = 589_000.0, 3_703_000.0  # lower left corner, UTM zone 54N
COLS, ROWS = W // CELL, H // CELL
random.seed(14)
np.random.seed(14)

srs = osr.SpatialReference()
srs.ImportFromEPSG(32654)
srs.SetAxisMappingStrategy(osr.OAMS_TRADITIONAL_GIS_ORDER)

# ---------------------------------------------------------------- terrain

X, Y = np.meshgrid(np.arange(COLS) * CELL + CELL / 2, np.arange(ROWS) * CELL + CELL / 2)


def coast(x):
    return 900 + 150 * np.sin(x / 1300) + 60 * np.sin(x / 470)


def river_x(y):
    return 4600 + 520 * np.sin(y / 1500) + 170 * np.sin(y / 640 + 1)


def branch_y(x):
    return 3050 + (x - 4700) * 0.30 + 130 * np.sin(x / 520)


def bump(cx, cy, amp, sx, sy):
    return amp * np.exp(-(((X - cx) / sx) ** 2 + ((Y - cy) / sy) ** 2))


def path_distance(points):
    """Distance from every cell to a polyline."""
    best = np.full(X.shape, 1e9)
    for (ax, ay), (bx, by) in zip(points, points[1:]):
        t = np.clip(((X - ax) * (bx - ax) + (Y - ay) * (by - ay)) / ((bx - ax) ** 2 + (by - ay) ** 2), 0, 1)
        best = np.minimum(best, np.hypot(X - ax - t * (bx - ax), Y - ay - t * (by - ay)))
    return best


def smooth_noise(size, amp):
    coarse = np.random.normal(0, 1, (ROWS // size + 3, COLS // size + 3))
    yi, xi = np.arange(ROWS) / size, np.arange(COLS) / size
    y0, x0 = yi.astype(int), xi.astype(int)
    fy = (yi - y0)[:, None]
    fx = (xi - x0)[None, :]
    fy, fx = fy * fy * (3 - 2 * fy), fx * fx * (3 - 2 * fx)
    a, b = coarse[np.ix_(y0, x0)], coarse[np.ix_(y0, x0 + 1)]
    c, d = coarse[np.ix_(y0 + 1, x0)], coarse[np.ix_(y0 + 1, x0 + 1)]
    return amp * ((a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy)


# The two hill villages, each at the end of a valley road.
OKUSAWA = [(6700, 4980), (6880, 5230), (6810, 5480), (7060, 5700), (7330, 5790), (7520, 6020), (7760, 6200)]
MINEYAMA = [(2500, 5150), (2330, 5380), (2380, 5640), (2120, 5820), (1880, 5880), (1700, 6090), (1480, 6200)]

plain = 1.4 + 0.0019 * np.maximum(Y - coast(X), 0)
hills = (
    bump(7500, 6300, 185, 1250, 900) + bump(8700, 5000, 90, 700, 900) + bump(1500, 6300, 170, 1250, 850)
    + bump(300, 4700, 95, 700, 900) + bump(1500, 2900, 40, 520, 430) + bump(7750, 1850, 46, 540, 470)
)
hills = hills * (1 + smooth_noise(35, 0.16) + smooth_noise(14, 0.10))
for road in (OKUSAWA, MINEYAMA):
    d = path_distance(road)
    hills *= 1 - 0.62 * np.exp(-((d / 210) ** 2))
    vx, vy = road[-1]
    hills *= 1 - 0.35 * np.exp(-(((X - vx) / 420) ** 2 + ((Y - vy) / 330) ** 2))
dem = plain + np.maximum(hills - 2, 0) + smooth_noise(22, 0.35)

river = np.abs(X - river_x(Y)) < 58 + 10 * np.sin(Y / 700)
branch = (np.abs(Y - branch_y(X)) < 24) & (X > river_x(Y))
sea = Y < coast(X)
near_bank = np.minimum(np.abs(X - river_x(Y)) / 160, 1)
dem = np.where(river, plain - 4.2, dem)
dem = np.where(branch, np.minimum(dem, plain) - 2.4, dem)
dem = np.where(sea, -1.5 - 0.012 * (coast(X) - Y), dem)
water = river | branch | sea

gy, gx = np.gradient(dem, CELL)
slope = np.degrees(np.arctan(np.hypot(gx, gy)))


def cell_of(x, y):
    return min(max(int(y / CELL), 0), ROWS - 1), min(max(int(x / CELL), 0), COLS - 1)


def at(grid, x, y):
    return grid[cell_of(x, y)]


# ---------------------------------------------------------------- hazards

def reach(mask, start):
    """Cells of `mask` connected to `start` (water only spreads where it can flow)."""
    seen = start & mask
    queue = deque(zip(*np.nonzero(seen)))
    while queue:
        r, c = queue.popleft()
        for dr, dc in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            a, b = r + dr, c + dc
            if 0 <= a < ROWS and 0 <= b < COLS and mask[a, b] and not seen[a, b]:
                seen[a, b] = True
                queue.append((a, b))
    return seen


def flood(rise, loss):
    """Depth of water when the river stands `rise` metres above the plain and loses `loss` m per km of spread."""
    d_main = np.abs(X - river_x(Y))
    d_branch = np.where(X > river_x(Y), np.abs(Y - branch_y(X)) + 500, 1e9)
    level = plain + rise - loss * np.minimum(d_main, d_branch) / 1000 + smooth_noise(30, 0.25)
    depth = np.where(sea, 0, level - dem)
    wet = reach((depth > 0.05) | river | branch, river | branch)
    # The river itself counts as flooded too: the map draws the water on top, and no gap is left along the banks.
    return np.where(river | branch, rise, np.where(wet & ~sea, np.maximum(depth, 0), 0))


flood_l1 = flood(1.5, 1.55)
flood_l2 = flood(3.7, 1.35)

# Shaking of an assumed earthquake (fault south-east of the city): falls with distance, grows on soft ground.
dist = np.hypot(X - 9800, Y + 2200) / 1000
soft = np.clip((14 - dem) / 14, 0, 1) * 0.42 + np.where(near_bank < 1, 0.16, 0)
quake = 6.62 - 0.115 * dist + soft - np.clip(dem / 200, 0, 1) * 0.45 + smooth_noise(26, 0.07)
quake = np.where(sea, 0, quake)

steep = (slope > 21) & ~water
for _ in range(3):  # the foot of a slope is in danger too
    grown = steep.copy()
    grown[1:] |= steep[:-1]; grown[:-1] |= steep[1:]; grown[:, 1:] |= steep[:, :-1]; grown[:, :-1] |= steep[:, 1:]
    steep = grown
zone = np.where(sea, 1, np.where(river | branch, 2, np.where(steep, 3, np.where(dem > 48, 4, 5))))

# ---------------------------------------------------------------- roads

nodes, edges = [], []  # nodes: (x, y); edges: dict
index = {}
STEP, NI, NJ = 150, 60, 47
MAIN, SECOND = 6, 3


def warp(i, j):
    x, y = i * STEP + 40, j * STEP + 60
    a = math.radians(4)
    x, y = x * math.cos(a) - y * math.sin(a) + 260, x * math.sin(a) + y * math.cos(a) - 260
    x += 60 * math.sin(y / 900) + 25 * math.sin(y / 330 + i)
    y += 55 * math.sin(x / 1000) + 22 * math.sin(x / 350 + j)
    main = i % MAIN == 0 or j % MAIN == 0
    jitter = 4 if main else 17
    return x + random.uniform(-jitter, jitter), y + random.uniform(-jitter, jitter)


def wet_between(p, q):
    n = max(int(math.dist(p, q) / 6), 1)
    return any(at(water, p[0] + (q[0] - p[0]) * k / n, p[1] + (q[1] - p[1]) * k / n) for k in range(n + 1))


def add_node(key, p):
    index[key] = len(nodes)
    nodes.append(p)
    return index[key]


for i in range(NI):
    for j in range(NJ):
        x, y = warp(i, j)
        if 60 < x < W - 60 and 60 < y < H - 60 and not at(water, x, y) and at(dem, x, y) < 44 and at(slope, x, y) < 13:
            r, c = cell_of(x, y)
            if not water[max(r - 2, 0):r + 3, max(c - 2, 0):c + 3].any():
                add_node((i, j), (x, y))


def kind(line):
    return "main" if line % MAIN == 0 else "second" if line % SECOND == 0 else "local"


def add_edge(a, b, cls, line, bridge=False, via=None):
    pts = [nodes[a], *(via or []), nodes[b]]
    width = {"main": 22, "second": 12, "local": random.choice([4, 4.5, 5, 6])}[cls]
    edges.append(dict(a=a, b=b, cls=cls, line=line, bridge=bridge, width=width, pts=pts))


GAP_LIMIT = 5
for (i, j), a in list(index.items()):
    for di, dj in ((1, 0), (0, 1)):
        line = ("h", j) if di else ("v", i)
        cls = kind(line[1])
        b = index.get((i + di, j + dj))
        if b is not None and not wet_between(nodes[a], nodes[b]):
            if cls == "local" and random.random() < 0.13:
                continue
            add_edge(a, b, cls, line)
        elif cls == "main" or (cls == "second" and di == 0):
            # The next node beyond the water: a bridge.
            for k in range(1 if b is not None else 2, GAP_LIMIT):
                b = index.get((i + di * k, j + dj * k))
                if b is not None:
                    if wet_between(nodes[a], nodes[b]) and not (nodes[a][1] < 1300 and nodes[b][1] < 1300 and di == 0):
                        mid = ((nodes[a][0] + nodes[b][0]) / 2, (nodes[a][1] + nodes[b][1]) / 2)
                        if not at(sea, *mid):
                            add_edge(a, b, cls, line, bridge=True)
                    break


def nearest(p, limit=None):
    best = min(range(limit or len(nodes)), key=lambda n: math.dist(nodes[n], p))
    return best


# Keep what hangs together.
def components(count, links):
    near = defaultdict(list)
    for a, b in links:
        near[a].append(b)
        near[b].append(a)
    seen, groups = set(), []
    for s in range(count):
        if s in seen:
            continue
        group, stack = [], [s]
        seen.add(s)
        while stack:
            n = stack.pop()
            group.append(n)
            for m in near[n]:
                if m not in seen:
                    seen.add(m)
                    stack.append(m)
        groups.append(group)
    return sorted(groups, key=len, reverse=True)


keep = set(components(len(nodes), [(e["a"], e["b"]) for e in edges])[0])
order = {n: k for k, n in enumerate(sorted(keep))}
nodes = [nodes[n] for n in sorted(keep)]
edges = [dict(e, a=order[e["a"]], b=order[e["b"]]) for e in edges if e["a"] in keep]
town = len(nodes)


def valley_road(points, name, spacing=110):
    prev = nearest(points[0], town)
    for p in points[1:]:
        add_node((name, len(nodes)), p)
        mid = ((nodes[prev][0] + p[0]) / 2 + random.uniform(-26, 26), (nodes[prev][1] + p[1]) / 2 + random.uniform(-26, 26))
        add_edge(prev, len(nodes) - 1, "second", (name, 0), via=[mid])
        edges[-1]["width"] = 7
        prev = len(nodes) - 1
    grid = {}
    cx, cy = points[-1]
    for u in range(-2, 3):
        for v in range(-1, 2):
            grid[u, v] = prev if (u, v) == (0, 0) else add_node((name, u, v), (cx + u * spacing + random.uniform(-18, 18), cy + v * spacing * 0.85 + random.uniform(-14, 14)))
    for (u, v), a in grid.items():
        for d in ((1, 0), (0, 1)):
            b = grid.get((u + d[0], v + d[1]))
            if b is not None and not (d == (0, 1) and u % 2):
                add_edge(a, b, "local", (name, 1))


valley_road(OKUSAWA, "okusawa")
valley_road(MINEYAMA, "mineyama")
# Mineyama has a second, narrow way down.
a = nearest((1200, 6130))
b = nearest((420, 3900), town)
add_edge(a, b, "local", ("old", 0), via=[(1010, 5850), (760, 5600), (690, 5250), (520, 4900), (560, 4500), (430, 4200)])

# Railway across the plain. Main roads pass below it.
rail = [(x, 2330 + 90 * math.sin(x / 1400) + 0.035 * x) for x in range(0, W + 1, 150)]


def crosses(p, q, r, s):
    def side(a, b, c):
        return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
    return side(p, q, r) * side(p, q, s) < 0 and side(r, s, p) * side(r, s, q) < 0


for e in edges:
    over = any(crosses(e["pts"][0], e["pts"][-1], r, s) for r, s in zip(rail, rail[1:]))
    e["underpass"] = over and e["cls"] != "local" and not e["bridge"]

H_NAMES = {6: "港通り", 12: "駅前通り", 18: "汐浜中央通り", 24: "柳原街道", 30: "北原通り", 36: "山麓道路"}
V_NAMES = {6: "西浜通り", 12: "若葉通り", 18: "大手通り", 24: "川端通り", 30: "市役所通り", 36: "本町通り", 42: "東野通り", 48: "松ヶ丘通り", 54: "臨海東通り"}
BRIDGES = {}
for e in edges:
    k, n = e["line"]
    if k == "okusawa":
        e["name"] = "奥沢谷線" if n == 0 else "奥沢集落内"
    elif k == "mineyama":
        e["name"] = "峰山線" if n == 0 else "峰山集落内"
    elif k == "old":
        e["name"] = "旧峰山林道"
    else:
        e["name"] = (H_NAMES if k == "h" else V_NAMES).get(n) or (f"市道{'東西' if k == 'h' else '南北'}{n}号")
main_bridges = sorted((e for e in edges if e["bridge"] and e["line"][0] == "h"), key=lambda e: e["pts"][0][1])
for e, name in zip(main_bridges, ["汐浜大橋", "中央橋", "川端橋", "柳原橋", "北原橋", "上流橋", "北大橋"]):
    e["name"] = name
for n, e in enumerate(sorted((e for e in edges if e["bridge"] and e["line"][0] == "v"), key=lambda e: e["pts"][0][0]), 1):
    e["name"] = f"東川{n}号橋"

# ---------------------------------------------------------------- districts

DISTRICTS = [  # name, reading, seed point, residents, share of people over 65
    ("港町", 3300, 1450, 3100, 34), ("西浜", 1100, 1650, 2900, 31), ("東浜", 6300, 1450, 3400, 29),
    ("臨海", 8300, 1300, 1200, 22), ("若葉台", 1500, 3000, 4200, 27), ("駅前", 3500, 2800, 5600, 24),
    ("本町", 5700, 2350, 5900, 28), ("松ヶ丘", 7700, 2300, 3900, 33), ("柳原", 3300, 4000, 4700, 30),
    ("川端", 5400, 3700, 3600, 32), ("東野", 7300, 3900, 3300, 26), ("北原", 4300, 5400, 3500, 35),
    ("奥沢", 7760, 6200, 420, 58), ("峰山", 1500, 6200, 510, 55), ("西野", 1500, 4300, 2700, 29),
]
wobx, woby = smooth_noise(40, 130), smooth_noise(40, 130)
# The hill villages stay small: what lies at the foot of the hills belongs to the town.
score = np.stack([np.hypot(X + wobx - d[1], Y + woby - d[2]) + (900 if d[3] < 600 else 0) for d in DISTRICTS])
district = np.where(sea, 0, score.argmin(axis=0) + 1)
# Regions must be one piece each.
for n in range(1, len(DISTRICTS) + 1):
    start = np.zeros_like(sea)
    start[cell_of(DISTRICTS[n - 1][1], DISTRICTS[n - 1][2])] = True
    whole = reach(district == n, start & (district == n))
    district = np.where((district == n) & ~whole, 0, district)
for _ in range(200):
    hole = (district == 0) & ~sea
    if not hole.any():
        break
    for shift, axis in ((1, 0), (-1, 0), (1, 1), (-1, 1)):
        moved = np.roll(district, shift, axis)
        district = np.where((district == 0) & ~sea, moved, district)

# ---------------------------------------------------------------- facilities

FACILITIES = [  # name, kind, wanted point, capacity, barrier-free, pets, generator, water, note
    ("港町小学校", "shelter", 3050, 1500, 620, 1, 1, 1, 1), ("西浜公民館", "shelter", 1150, 1750, 240, 0, 0, 0, 1),
    ("東浜小学校", "shelter", 6450, 1500, 680, 1, 0, 1, 1), ("臨海スポーツセンター", "shelter", 8150, 1500, 1400, 1, 1, 1, 1),
    ("若葉台中学校", "shelter", 1500, 3050, 1400, 1, 1, 1, 1), ("駅前市民ホール", "shelter", 3650, 2850, 760, 1, 0, 1, 0),
    ("市立中央体育館", "shelter", 5850, 2500, 1350, 1, 1, 1, 1), ("本町小学校", "shelter", 5350, 2050, 590, 0, 0, 1, 1),
    ("松ヶ丘高等学校", "shelter", 7700, 2150, 1700, 1, 1, 1, 1), ("柳原小学校", "shelter", 3150, 4050, 640, 1, 0, 1, 1),
    ("川端公民館", "shelter", 5250, 3850, 210, 0, 0, 0, 0), ("東野中学校", "shelter", 7450, 4050, 870, 1, 1, 1, 1),
    ("北原小学校", "shelter", 4000, 5450, 560, 1, 0, 0, 1), ("奥沢集会所", "shelter", 7760, 6200, 110, 0, 1, 1, 1),
    ("峰山分校", "shelter", 1480, 6200, 180, 0, 1, 1, 1), ("西野小学校", "shelter", 1500, 4350, 800, 1, 1, 0, 1),
    ("汐浜市役所（災害対策本部）", "hq", 5650, 3000, 0, 0, 0, 0, 0), ("中央消防署", "fire", 5150, 2650, 0, 0, 0, 0, 0),
    ("西消防署", "fire", 2100, 3500, 0, 0, 0, 0, 0), ("東消防分署", "fire", 7300, 3000, 0, 0, 0, 0, 0),
    ("汐浜警察署", "police", 3950, 3100, 0, 0, 0, 0, 0), ("東警察分署", "police", 6750, 2350, 0, 0, 0, 0, 0),
    ("市立病院", "hospital", 5950, 3400, 0, 0, 0, 0, 0), ("西部病院", "hospital", 2300, 2500, 0, 0, 0, 0, 0),
    ("道路管理事務所", "road", 6300, 2800, 0, 0, 0, 0, 0),
]

# ---------------------------------------------------------------- buildings


def make_buildings():
    out, used = [], defaultdict(list)
    stations = [(3500, 2700, 900), (5700, 2600, 1100)]
    for e in edges:
        if e["bridge"] or e["name"] == "旧峰山林道" or e["name"].endswith("谷線") or e["name"] == "峰山線":
            continue
        (ax, ay), (bx, by) = e["pts"][0], e["pts"][-1]
        length = math.hypot(bx - ax, by - ay)
        ux, uy = (bx - ax) / length, (by - ay) / length
        for side in (-1, 1):
            along = 14 + random.uniform(0, 14)
            while along < length - 22:
                cx0, cy0 = ax + ux * along, ay + uy * along
                centre = max(math.exp(-((math.hypot(cx0 - sx, cy0 - sy) / s) ** 2)) for sx, sy, s in stations)
                w = random.uniform(11, 19) + 15 * centre * random.random()
                d = random.uniform(10, 15) + 13 * centre * random.random()
                if random.random() < (0.25 if centre > 0.2 or "集落" in e["name"] else 0.62):
                    along += w + 8
                    continue
                off = side * (e["width"] / 2 + 5 + d / 2)
                cx, cy = cx0 + ux * w / 2 - uy * off, cy0 + uy * w / 2 + ux * off
                key = (int(cx // 40), int(cy // 40))
                r = math.hypot(w, d) / 2
                clash = any(
                    math.hypot(cx - ox, cy - oy) < (r + o) * 0.80
                    for gx in (-1, 0, 1) for gy in (-1, 0, 1) for ox, oy, o in used[key[0] + gx, key[1] + gy]
                )
                if not clash and not at(water, cx, cy) and at(slope, cx, cy) < 16:
                    used[key].append((cx, cy, r))
                    h = 6 + random.random() * 4 + centre * random.random() ** 2 * 62
                    c = [(cx + ux * a - uy * b, cy + uy * a + ux * b) for a, b in ((-w / 2, -d / 2), (w / 2, -d / 2), (w / 2, d / 2), (-w / 2, d / 2))]
                    out.append((round(h, 1), c))
                along += w + random.uniform(5, 16)
    return out


buildings = make_buildings()

# ---------------------------------------------------------------- files

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
transform = (E0, CELL, 0, N0 + H, 0, -CELL)


def raster(name, grid, dtype, nodata=None):
    ds = gdal.GetDriverByName("GTiff").Create(f"{out}/{name}.tif", COLS, ROWS, 1, dtype, ["COMPRESS=DEFLATE", "TILED=YES"])
    ds.SetGeoTransform(transform)
    ds.SetProjection(srs.ExportToWkt())
    band = ds.GetRasterBand(1)
    if nodata is not None:
        band.SetNoDataValue(nodata)
    band.WriteArray(np.flipud(grid))
    ds.FlushCache()


raster("dem", dem.astype(np.float32), gdal.GDT_Float32)
raster("flood_l1", flood_l1.astype(np.float32), gdal.GDT_Float32, 0)
raster("flood_l2", flood_l2.astype(np.float32), gdal.GDT_Float32, 0)
raster("quake", quake.astype(np.float32), gdal.GDT_Float32, 0)
raster("zone", zone.astype(np.uint8), gdal.GDT_Byte)
raster("district", district.astype(np.uint8), gdal.GDT_Byte, 0)

path = f"{out}/city.gpkg"
if os.path.exists(path):
    os.remove(path)
pack = ogr.GetDriverByName("GPKG").CreateDataSource(path)


def layer(name, geom_type, fields, rows):
    lyr = pack.CreateLayer(name, srs, geom_type)
    kinds = {int: ogr.OFTInteger, float: ogr.OFTReal, str: ogr.OFTString}
    for f, t in fields.items():
        lyr.CreateField(ogr.FieldDefn(f, kinds[t]))
    lyr.StartTransaction()
    for geom, values in rows:
        feat = ogr.Feature(lyr.GetLayerDefn())
        for f, v in values.items():
            feat.SetField(f, v)
        feat.SetGeometry(geom)
        lyr.CreateFeature(feat)
    lyr.CommitTransaction()


def world(p):
    return E0 + p[0], N0 + p[1]


def point(p):
    g = ogr.Geometry(ogr.wkbPoint)
    g.AddPoint_2D(*world(p))
    return g


def line_of(pts):
    g = ogr.Geometry(ogr.wkbLineString)
    for p in pts:
        g.AddPoint_2D(*world(p))
    return g


def ring_of(pts):
    r = ogr.Geometry(ogr.wkbLinearRing)
    for p in [*pts, pts[0]]:
        r.AddPoint_2D(*world(p))
    g = ogr.Geometry(ogr.wkbPolygon)
    g.AddGeometry(r)
    return g


layer("node", ogr.wkbPoint, {"id": int}, ((point(p), {"id": n}) for n, p in enumerate(nodes, 1)))
layer("edge", ogr.wkbLineString,
      {"id": int, "a": int, "b": int, "name": str, "class": str, "width_m": float, "bridge": int, "underpass": int},
      ((line_of(e["pts"]), {"id": n, "a": e["a"] + 1, "b": e["b"] + 1, "name": e["name"], "class": e["cls"], "width_m": e["width"],
                            "bridge": int(e["bridge"]), "underpass": int(e["underpass"])}) for n, e in enumerate(edges, 1)))
layer("building", ogr.wkbPolygon, {"height": float}, ((ring_of(c), {"height": h}) for h, c in buildings))
layer("rail", ogr.wkbLineString, {"name": str}, [(line_of(rail), {"name": "汐浜線"})])
layer("district_info", ogr.wkbPoint, {"id": int, "name": str, "residents": int, "over65": int},
      ((point((d[1], d[2])), {"id": n, "name": d[0], "residents": d[3], "over65": round(d[3] * d[4] / 100)}) for n, d in enumerate(DISTRICTS, 1)))


def facility_rows():
    for name, k, x, y, cap, bf, pet, gen, wat in FACILITIES:
        n = nearest((x, y))
        # Beside the junction, not on it.
        px, py = nodes[n][0] + 24, nodes[n][1] + 24
        if at(water, px, py):
            px, py = nodes[n][0] - 24, nodes[n][1] + 24
        yield point((px, py)), dict(name=name, kind=k, capacity=cap, barrier_free=bf, pets=pet, generator=gen, water=wat)


layer("facility", ogr.wkbPoint, {"name": str, "kind": str, "capacity": int, "barrier_free": int, "pets": int, "generator": int, "water": int}, facility_rows())
pack = None

groups = components(len(nodes), [(e["a"], e["b"]) for e in edges])
print(f"nodes {len(nodes)}, edges {len(edges)}, bridges {[e['name'] for e in edges if e['bridge']]}")
print(f"underpasses {sum(e['underpass'] for e in edges)}, buildings {len(buildings)}, connected parts {len(groups)}")
print(f"flooded: planned {100 * (flood_l1 > 0).sum() / (~sea).sum():.0f} %, largest {100 * (flood_l2 > 0).sum() / (~sea).sum():.0f} % of the land; deepest {flood_l2.max():.1f} m")
land = quake[~sea]
print(f"shaking {land.min():.2f} to {land.max():.2f}; steep {100 * steep.sum() / (~sea).sum():.0f} %")
assert len(groups) == 1, "the road network must hang together"
