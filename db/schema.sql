-- Shirube: geography, hazards and the state of the response.
-- Everything is stored in UTM zone 54N (EPSG:32654), so lengths and areas are metres.
CREATE EXTENSION IF NOT EXISTS postgis;

-- ------------------------------------------------------------ geography (made by gis/, never edited in the app)

CREATE TABLE district (
  id int PRIMARY KEY, name text NOT NULL UNIQUE, residents int NOT NULL, over65 int NOT NULL,
  geom geometry(MultiPolygon, 32654) NOT NULL);
CREATE INDEX ON district USING gist (geom);

CREATE TABLE road_node (id int PRIMARY KEY, district_id int REFERENCES district, geom geometry(Point, 32654) NOT NULL);
CREATE INDEX ON road_node USING gist (geom);

CREATE TABLE road_edge (
  id int PRIMARY KEY,
  a int NOT NULL REFERENCES road_node, b int NOT NULL REFERENCES road_node,
  name text NOT NULL, class text NOT NULL CHECK (class IN ('main','second','local')),
  width_m real NOT NULL, bridge boolean NOT NULL, underpass boolean NOT NULL,
  length_m real NOT NULL,
  -- worst value along the road, taken from the hazard polygons when the data is loaded
  depth_l1 real NOT NULL DEFAULT 0, depth_l2 real NOT NULL DEFAULT 0,
  shaking real NOT NULL DEFAULT 0, steep boolean NOT NULL DEFAULT false,
  geom geometry(LineString, 32654) NOT NULL);
CREATE INDEX ON road_edge USING gist (geom);

CREATE TABLE building (id int PRIMARY KEY, district_id int REFERENCES district, height real NOT NULL,
  depth_l1 real NOT NULL DEFAULT 0, depth_l2 real NOT NULL DEFAULT 0, geom geometry(Polygon, 32654) NOT NULL);
CREATE INDEX ON building USING gist (geom);
CREATE INDEX ON building (district_id);

CREATE TABLE ground (id serial PRIMARY KEY, kind text NOT NULL CHECK (kind IN ('sea','river','steep','forest','town')), geom geometry(MultiPolygon, 32654) NOT NULL);
CREATE INDEX ON ground USING gist (geom);
CREATE TABLE contour (id serial PRIMARY KEY, elev real NOT NULL, geom geometry(MultiLineString, 32654) NOT NULL);
CREATE INDEX ON contour USING gist (geom);
CREATE TABLE rail (id serial PRIMARY KEY, name text NOT NULL, geom geometry(MultiLineString, 32654) NOT NULL);

CREATE TABLE hazard_flood (id serial PRIMARY KEY, scenario text NOT NULL CHECK (scenario IN ('l1','l2')),
  depth_min real NOT NULL, depth_max real NOT NULL, geom geometry(MultiPolygon, 32654) NOT NULL);
CREATE INDEX ON hazard_flood USING gist (geom);
CREATE TABLE hazard_quake (id serial PRIMARY KEY, shaking_min real NOT NULL, shaking_max real NOT NULL, label text NOT NULL,
  geom geometry(MultiPolygon, 32654) NOT NULL);
CREATE INDEX ON hazard_quake USING gist (geom);

CREATE TABLE facility (id serial PRIMARY KEY, name text NOT NULL, kind text NOT NULL CHECK (kind IN ('hq','fire','police','hospital','road')),
  node_id int NOT NULL REFERENCES road_node, geom geometry(Point, 32654) NOT NULL);

-- ------------------------------------------------------------ people

CREATE TABLE org (id text PRIMARY KEY, name text NOT NULL, short text NOT NULL, sort int NOT NULL);
CREATE TABLE app_user (
  id serial PRIMARY KEY, login text NOT NULL UNIQUE, name text NOT NULL,
  org_id text NOT NULL REFERENCES org, role text NOT NULL CHECK (role IN ('command','fire','police','shelter','road','field')),
  password text NOT NULL);
CREATE TABLE session (token_hash bytea PRIMARY KEY, user_id int NOT NULL REFERENCES app_user ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now(), expires_at timestamptz NOT NULL);

-- ------------------------------------------------------------ the response

-- One row: what the headquarters currently assumes. Routes and warnings follow it.
CREATE TABLE situation (
  only_row boolean PRIMARY KEY DEFAULT true CHECK (only_row),
  mode text NOT NULL DEFAULT 'normal' CHECK (mode IN ('normal','quake','flood','typhoon')),
  hazard text NOT NULL DEFAULT 'none' CHECK (hazard IN ('none','flood_l1','flood_l2','quake')),
  title text NOT NULL DEFAULT '平常体制', since timestamptz NOT NULL DEFAULT now(), exercise boolean NOT NULL DEFAULT false);
INSERT INTO situation DEFAULT VALUES;

CREATE TABLE shelter (
  id serial PRIMARY KEY, name text NOT NULL UNIQUE CHECK (length(name) BETWEEN 2 AND 60),
  capacity int NOT NULL CHECK (capacity BETWEEN 1 AND 20000),
  occupancy int NOT NULL DEFAULT 0 CHECK (occupancy >= 0),
  status text NOT NULL DEFAULT 'closed' CHECK (status IN ('closed','preparing','open')),
  barrier_free boolean NOT NULL DEFAULT false, pets boolean NOT NULL DEFAULT false,
  generator boolean NOT NULL DEFAULT false, water boolean NOT NULL DEFAULT false,
  note text NOT NULL DEFAULT '', node_id int NOT NULL REFERENCES road_node,
  updated_at timestamptz NOT NULL DEFAULT now(), exercise boolean NOT NULL DEFAULT false,
  geom geometry(Point, 32654) NOT NULL);
CREATE TABLE shelter_count (id bigserial PRIMARY KEY, shelter_id int NOT NULL REFERENCES shelter ON DELETE CASCADE,
  occupancy int NOT NULL, at timestamptz NOT NULL DEFAULT now(), by_user text NOT NULL);
CREATE INDEX ON shelter_count (shelter_id, at);

CREATE TABLE closure (
  id serial PRIMARY KEY, edge_id int NOT NULL REFERENCES road_edge,
  kind text NOT NULL CHECK (kind IN ('closed','walk_only')),
  cause text NOT NULL CHECK (cause IN ('flood','collapse','landslide','bridge','works','accident','fire')),
  note text NOT NULL DEFAULT '', org_id text NOT NULL REFERENCES org,
  since timestamptz NOT NULL DEFAULT now(), lifted_at timestamptz, exercise boolean NOT NULL DEFAULT false);
-- A road can be closed once at a time.
CREATE UNIQUE INDEX closure_active ON closure (edge_id) WHERE lifted_at IS NULL;

CREATE TABLE incident (
  id serial PRIMARY KEY,
  kind text NOT NULL CHECK (kind IN ('rescue','fire','flood','landslide','medical','road','shelter')),
  hazard text NOT NULL DEFAULT 'normal' CHECK (hazard IN ('normal','quake','flood','typhoon')),
  urgency int NOT NULL CHECK (urgency BETWEEN 1 AND 4), -- 1 is the most urgent
  title text NOT NULL CHECK (length(title) BETWEEN 2 AND 80), detail text NOT NULL DEFAULT '',
  people int CHECK (people >= 0), caller text NOT NULL DEFAULT '',
  status text NOT NULL DEFAULT 'new' CHECK (status IN ('new','active','done')),
  opened_at timestamptz NOT NULL DEFAULT now(), closed_at timestamptz,
  node_id int NOT NULL REFERENCES road_node, exercise boolean NOT NULL DEFAULT false,
  geom geometry(Point, 32654) NOT NULL);
CREATE TABLE incident_note (id bigserial PRIMARY KEY, incident_id int NOT NULL REFERENCES incident ON DELETE CASCADE,
  at timestamptz NOT NULL DEFAULT now(), by_user text NOT NULL, org_id text REFERENCES org, body text NOT NULL);
CREATE INDEX ON incident_note (incident_id, id);

CREATE TABLE report (
  id serial PRIMARY KEY, client_key text UNIQUE, -- made by the sender, so a repeated report is stored once
  kind text NOT NULL CHECK (kind IN ('building','road','flood','landslide','fire','injury','lifeline')),
  severity int NOT NULL CHECK (severity BETWEEN 1 AND 3), -- 3 is the worst
  body text NOT NULL CHECK (length(body) BETWEEN 2 AND 500),
  source text NOT NULL CHECK (source IN ('web','mobile')), by_user text NOT NULL, org_id text NOT NULL REFERENCES org,
  observed_at timestamptz NOT NULL, received_at timestamptz NOT NULL DEFAULT now(),
  status text NOT NULL DEFAULT 'new' CHECK (status IN ('new','linked','duplicate','dismissed')),
  incident_id int REFERENCES incident ON DELETE SET NULL, duplicate_of int REFERENCES report ON DELETE SET NULL,
  exercise boolean NOT NULL DEFAULT false, geom geometry(Point, 32654) NOT NULL);
CREATE INDEX ON report USING gist (geom);

CREATE TABLE unit (
  id serial PRIMARY KEY, call_sign text NOT NULL UNIQUE, kind text NOT NULL CHECK (kind IN ('fire','ambulance','police','road')),
  org_id text NOT NULL REFERENCES org, base_node int NOT NULL REFERENCES road_node,
  status text NOT NULL DEFAULT 'ready' CHECK (status IN ('ready','moving','onscene','returning')),
  incident_id int REFERENCES incident ON DELETE SET NULL,
  node_id int NOT NULL REFERENCES road_node, -- last known junction
  -- the current drive; the position in between is a matter of time
  route jsonb, departed_at timestamptz, seconds real);

CREATE TABLE area (
  id serial PRIMARY KEY, name text NOT NULL CHECK (length(name) BETWEEN 2 AND 60),
  level int NOT NULL CHECK (level BETWEEN 3 AND 5), -- 3 elderly evacuate, 4 evacuate, 5 danger to life
  reason text NOT NULL DEFAULT '', org_id text NOT NULL REFERENCES org,
  issued_at timestamptz NOT NULL DEFAULT now(), lifted_at timestamptz, exercise boolean NOT NULL DEFAULT false,
  residents int NOT NULL, over65 int NOT NULL, buildings int NOT NULL, -- counted when the area is issued
  geom geometry(MultiPolygon, 32654) NOT NULL);
CREATE INDEX ON area USING gist (geom);

CREATE TABLE bulletin (
  id serial PRIMARY KEY, kind text NOT NULL CHECK (kind IN ('info','request','decision')),
  title text NOT NULL CHECK (length(title) BETWEEN 2 AND 80), body text NOT NULL DEFAULT '',
  org_id text NOT NULL REFERENCES org, by_user text NOT NULL, at timestamptz NOT NULL DEFAULT now(),
  to_orgs text[] NOT NULL, exercise boolean NOT NULL DEFAULT false);
CREATE TABLE bulletin_ack (bulletin_id int NOT NULL REFERENCES bulletin ON DELETE CASCADE, org_id text NOT NULL REFERENCES org,
  by_user text NOT NULL, at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY (bulletin_id, org_id));

CREATE TABLE audit (id bigserial PRIMARY KEY, at timestamptz NOT NULL DEFAULT now(), by_user text NOT NULL, action text NOT NULL,
  target text NOT NULL, detail text NOT NULL DEFAULT '');

-- ------------------------------------------------------------ views

-- Residents live in the buildings: tall houses hold more people.
CREATE VIEW building_people AS
SELECT b.id, b.district_id, b.depth_l1, b.depth_l2, b.geom,
       d.residents * w.weight / sum(w.weight) OVER (PARTITION BY b.district_id) AS residents,
       d.over65 * w.weight / sum(w.weight) OVER (PARTITION BY b.district_id) AS over65
FROM building b JOIN district d ON d.id = b.district_id
CROSS JOIN LATERAL (SELECT ST_Area(b.geom) * greatest(b.height / 3, 1) AS weight) w;

-- What GeoServer may read. It has its own database role without access to people and sessions.
CREATE SCHEMA pub;
CREATE VIEW pub.road AS SELECT id, name, class, width_m, bridge, underpass, depth_l1, depth_l2, shaking, geom FROM road_edge;
CREATE VIEW pub.building AS SELECT id, height, geom FROM building;
CREATE VIEW pub.ground AS SELECT id, kind, geom FROM ground;
CREATE VIEW pub.contour AS SELECT id, elev, geom FROM contour;
CREATE VIEW pub.rail AS SELECT id, name, geom FROM rail;
CREATE VIEW pub.district AS SELECT id, name, residents, over65, geom FROM district;
CREATE VIEW pub.flood_l1 AS SELECT id, depth_min, depth_max, geom FROM hazard_flood WHERE scenario = 'l1';
CREATE VIEW pub.flood_l2 AS SELECT id, depth_min, depth_max, geom FROM hazard_flood WHERE scenario = 'l2';
CREATE VIEW pub.quake AS SELECT id, shaking_min, shaking_max, label, geom FROM hazard_quake;
