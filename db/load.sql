-- Moves what ogr2ogr put into the schema "load" to its place and works out what each road and building is exposed to.
SET client_min_messages = warning;
BEGIN;
TRUNCATE district, road_node, road_edge, building, ground, contour, rail, hazard_flood, hazard_quake, facility, shelter, closure, incident, report, unit, area RESTART IDENTITY CASCADE;

-- Borders are smoothed together, so neighbours still share them.
INSERT INTO district (id, name, residents, over65, geom)
SELECT i.id, i.name, i.residents, i.over65, ST_Multi(s.geom)
FROM (SELECT id, ST_CoverageSimplify(geom, 25) OVER () AS geom FROM (SELECT id, ST_Union(geom) AS geom FROM load.district WHERE id > 0 GROUP BY id) u) s
JOIN load.district_info i USING (id);

INSERT INTO ground (kind, geom)
SELECT (ARRAY['sea','river','steep','forest','town'])[kind], ST_Multi(ST_SimplifyPreserveTopology(ST_Buffer(ST_Buffer(ST_MakeValid(geom), 9), -9), 4))
FROM load.zone WHERE kind < 5 AND ST_Area(geom) > 1500;
INSERT INTO contour (elev, geom) SELECT elev, ST_Multi(ST_Simplify(geom, 3)) FROM load.contour WHERE elev >= 10 AND ST_Length(geom) > 150;
INSERT INTO rail (name, geom) SELECT name, geom FROM load.rail;

INSERT INTO hazard_flood (scenario, depth_min, depth_max, geom)
SELECT s, dmin, dmax, ST_Multi(ST_CollectionExtract(ST_MakeValid(ST_SimplifyPreserveTopology(geom, 4)), 3))
FROM (SELECT 'l1' AS s, dmin, dmax, geom FROM load.flood_l1 UNION ALL SELECT 'l2', dmin, dmax, geom FROM load.flood_l2) f
WHERE dmin >= 0.049;
INSERT INTO hazard_quake (shaking_min, shaking_max, label, geom)
SELECT imin, imax, CASE WHEN imin >= 6.49 THEN '7' WHEN imin >= 5.99 THEN '6強' WHEN imin >= 5.49 THEN '6弱' WHEN imin >= 4.99 THEN '5強' ELSE '5弱' END,
       ST_Multi(ST_CollectionExtract(ST_MakeValid(ST_SimplifyPreserveTopology(geom, 4)), 3))
FROM load.quake WHERE imin >= 4.49;

INSERT INTO road_node (id, geom) SELECT id, ST_GeometryN(geom, 1) FROM load.node;
UPDATE road_node n SET district_id = (SELECT id FROM district d ORDER BY d.geom <-> n.geom LIMIT 1);
INSERT INTO road_edge (id, a, b, name, class, width_m, bridge, underpass, length_m, geom)
SELECT id, a, b, name, class, width_m, bridge = 1, underpass = 1, ST_Length(ST_GeometryN(geom, 1)), ST_GeometryN(geom, 1) FROM load.edge;

-- Worst depth on at least 8 m of road. Bridges stand above the water; an underpass is 1.5 m lower than its surroundings.
UPDATE road_edge e SET
  depth_l1 = CASE WHEN bridge THEN 0 ELSE coalesce(x.l1, 0) + CASE WHEN underpass AND x.l1 > 0 THEN 1.5 ELSE 0 END END,
  depth_l2 = CASE WHEN bridge THEN 0 ELSE coalesce(x.l2, 0) + CASE WHEN underpass AND x.l2 > 0 THEN 1.5 ELSE 0 END END
FROM (SELECT e2.id, max(h.depth_max) FILTER (WHERE scenario = 'l1') l1, max(h.depth_max) FILTER (WHERE scenario = 'l2') l2
      FROM road_edge e2 JOIN hazard_flood h ON ST_Intersects(e2.geom, h.geom) AND ST_Length(ST_Intersection(e2.geom, h.geom)) > 8 GROUP BY e2.id) x
WHERE x.id = e.id;
UPDATE road_edge e SET shaking = coalesce((SELECT max(shaking_min) FROM hazard_quake q WHERE ST_Intersects(q.geom, e.geom)), 0),
  steep = EXISTS (SELECT 1 FROM ground g WHERE g.kind = 'steep' AND ST_Intersects(g.geom, e.geom));

INSERT INTO building (id, height, geom) SELECT fid, height, ST_GeometryN(geom, 1) FROM load.building;
UPDATE building b SET district_id = (SELECT id FROM district d ORDER BY d.geom <-> ST_Centroid(b.geom) LIMIT 1);
UPDATE building b SET depth_l1 = coalesce(x.l1, 0), depth_l2 = coalesce(x.l2, 0)
FROM (SELECT b2.id, max(depth_max) FILTER (WHERE scenario = 'l1') l1, max(depth_max) FILTER (WHERE scenario = 'l2') l2
      FROM building b2 JOIN hazard_flood h ON ST_Intersects(h.geom, ST_Centroid(b2.geom)) GROUP BY b2.id) x WHERE x.id = b.id;

INSERT INTO facility (name, kind, node_id, geom)
SELECT name, kind, (SELECT id FROM road_node n ORDER BY n.geom <-> f.geom LIMIT 1), ST_GeometryN(geom, 1) FROM load.facility f WHERE kind <> 'shelter' ORDER BY fid;
INSERT INTO shelter (name, capacity, barrier_free, pets, generator, water, node_id, geom)
SELECT name, capacity, barrier_free = 1, pets = 1, generator = 1, water = 1, (SELECT id FROM road_node n ORDER BY n.geom <-> f.geom LIMIT 1), ST_GeometryN(geom, 1)
FROM load.facility f WHERE kind = 'shelter' ORDER BY fid;

COMMIT;
DROP SCHEMA load CASCADE;
ANALYZE;
