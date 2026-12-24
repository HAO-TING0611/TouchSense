# -*- coding: utf-8 -*-
"""
Turns the glove's CAD assembly into the small line model that the App draws (app/src/main/res/raw/glove.bin).

    python build_model.py --step V2.step --straps <folder> --arm <arm.stl> --out glove.bin [--work <cache folder>]

Needs cadquery (OCP), vtk, scipy and numpy. The parts are cached in the work folder: after a change of the numbers
below only the parts are meshed again (about 20 s); delete the folder when the CAD file has changed.

What the file holds, per part: triangles to hide what is behind (they get the color of the card), the edges between
faces that meet at an angle, and the triangles of curved faces, from which the App finds the outline for the current
view. Every line knows how large the thing is that it belongs to, so small details can fade out on a small picture.
"""
import argparse, json, math, os, struct, zlib
from concurrent.futures import ProcessPoolExecutor
import numpy as np

# The glove's own directions: M main body, H sensor head (tilted), B battery box. Millimetres; x to the little finger, y to the fingertips, z up.
MZ, HY, HZ = np.array([0, .0872, .9962]), np.array([0, .9962, .0872]), np.array([0, -.0872, .9962])
BZ = np.array([0, .1116, .9938])

# id: (index in the assembly, moves this way when the glove opens, smallest body, smallest detail, mesh tolerance, angle between two triangles)
PARTS = {
    "base":     (0,  MZ * 0,               2.0, 1.6, .40, .50),
    "cover":    (1,  MZ * 66,              2.0, 1.6, .30, .45),
    "front":    (2,  HY * 66,              2.0, 1.4, .25, .45),
    "ring":     (3,  MZ * 72,              2.0, 1.0, .10, .36),
    "arc":      (4,  MZ * 66,              2.0, 1.0, .10, .36),
    "pipe":     (5,  MZ * 48,              2.0, 1.0, .15, .50),
    "pod_l":    (6,  MZ * -30,             2.0, 1.2, .25, .50),
    "pod_r":    (7,  MZ * -30,             2.0, 1.2, .25, .50),
    "pod_f":    (8,  MZ * -30,             2.0, 1.2, .25, .50),
    "pod_b":    (9,  MZ * -30,             2.0, 1.2, .25, .50),
    "pad":      (10, MZ * -14,             2.0, 1.4, .40, .50),
    "box":      (11, BZ * 0,               2.0, 1.4, .30, .45),
    "lid":      (12, BZ * 34,              2.0, 1.4, .30, .45),
    "box_pad":  (13, BZ * -14,             2.0, 1.4, .30, .50),
    "board":    (14, MZ * 16,              4.5, 1.8, .20, .50),
    "head":     (15, HY * 18,              4.0, 1.8, .20, .50),
    "socket":   (16, HY * 18,              6.0, 1.2, .20, .50),
    "devkit":   (17, MZ * 36,              2.4, 0.9, .15, .50),
    "camera":   (18, HY * 42,              3.0, 1.0, .08, .40),
    "thermal":  (19, HY * 46 - HZ * 8,     1.0, 0.8, .08, .30),
    "distance": (20, HY * 42 + HZ * 4,     1.0, 0.8, .08, .30),
    "motor_l":  (21, MZ * -38,             0.8, 0.8, .06, .30),
    "motor_r":  (22, MZ * -38,             0.8, 0.8, .06, .30),
    "motor_f":  (23, MZ * -38,             0.8, 0.8, .06, .30),
    "motor_b":  (24, MZ * -38,             0.8, 0.8, .06, .30),
    "cell":     (25, BZ * 17,              0.8, 0.8, .10, .36),
    "guard":    (26, BZ * 17,              0.8, 0.8, .10, .50),
}
STRAPS = ["掌片_指側", "掌片_腕側", "掌片_掌心", "腕帶", "彈性套"]
ARM_TRIANGLES, STRAP_TRIANGLES = 6000, 900
CREASE = 24            # degrees between two faces that make an edge


# ---------------------------------------------------------------- the CAD file, one shape per part

def split(step, work):
    from OCP.STEPCAFControl import STEPCAFControl_Reader
    from OCP.TDocStd import TDocStd_Document
    from OCP.TCollection import TCollection_ExtendedString
    from OCP.XCAFDoc import XCAFDoc_DocumentTool, XCAFDoc_ShapeTool as ST
    from OCP.TDataStd import TDataStd_Name
    from OCP.TDF import TDF_LabelSequence, TDF_Label
    from OCP.TopLoc import TopLoc_Location
    from OCP.BRepTools import BRepTools
    doc = TDocStd_Document(TCollection_ExtendedString("x"))
    r = STEPCAFControl_Reader(); r.SetNameMode(True); r.SetColorMode(False)
    r.ReadFile(step); r.Transfer(doc)

    def name(l):
        n = TDataStd_Name()
        return n.Get().ToExtString() if l.FindAttribute(TDataStd_Name.GetID_s(), n) else ""

    def walk(label, loc, depth):
        real = label
        if ST.IsReference_s(label):
            real = TDF_Label(); ST.GetReferredShape_s(label, real)
            loc = loc.Multiplied(ST.GetLocation_s(label))
        if depth == 2:
            yield name(real), ST.GetShape_s(real).Located(loc); return
        kids = TDF_LabelSequence(); ST.GetComponents_s(real, kids)
        for k in range(1, kids.Length() + 1): yield from walk(kids.Value(k), loc, depth + 1)

    roots = TDF_LabelSequence(); XCAFDoc_DocumentTool.ShapeTool_s(doc.Main()).GetFreeShapes(roots)
    names = []
    for i in range(1, roots.Length() + 1):
        for n, shape in walk(roots.Value(i), TopLoc_Location(), 0):
            BRepTools.Write_s(shape, os.path.join(work, f"{len(names)}.brep")); names.append(n)
    json.dump(names, open(os.path.join(work, "names.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)


# ---------------------------------------------------------------- one part

def weld(P, eps):
    _, first, inv = np.unique(np.round(P / eps).astype(np.int64), axis=0, return_index=True, return_inverse=True)
    return first, inv.ravel()


def extent(shape):
    from OCP.Bnd import Bnd_Box
    from OCP.BRepBndLib import BRepBndLib
    b = Bnd_Box(); b.SetGap(0.0); BRepBndLib.Add_s(shape, b, False)
    return 0.0 if b.IsVoid() else math.sqrt(b.SquareExtent())


def simplified(shape, body, detail):
    """The bodies that are large enough, without small holes: how large each is, and its faces."""
    from OCP.TopExp import TopExp_Explorer
    from OCP.TopAbs import TopAbs_FACE, TopAbs_SOLID, TopAbs_FORWARD, TopAbs_REVERSED, TopAbs_WIRE
    from OCP.TopoDS import TopoDS, TopoDS_Compound, TopoDS_Iterator
    from OCP.BRep import BRep_Builder
    from OCP.BRepAdaptor import BRepAdaptor_Surface
    from OCP.BRepTools import BRepTools
    from OCP.GeomAbs import GeomAbs_Plane, GeomAbs_Cylinder
    build = BRep_Builder()
    solids = TopExp_Explorer(shape, TopAbs_SOLID)
    while solids.More():
        solid = solids.Current(); solids.Next(); size = extent(solid)
        if size < body: continue
        out = TopoDS_Compound(); build.MakeCompound(out)
        faces = TopExp_Explorer(solid, TopAbs_FACE)
        while faces.More():
            face = TopoDS.Face_s(faces.Current()); faces.Next()
            s = BRepAdaptor_Surface(face, True)
            if s.GetType() == GeomAbs_Cylinder and 2 * s.Cylinder().Radius() < detail:
                # Concave: the wall of a small hole.
                u, v = (s.FirstUParameter() + s.LastUParameter()) / 2, (s.FirstVParameter() + s.LastVParameter()) / 2
                right_handed = s.Cylinder().Position().Direct()
                if (face.Orientation() == TopAbs_REVERSED) == right_handed: continue
            if s.GetType() == GeomAbs_Plane:
                forward = TopoDS.Face_s(face.Oriented(TopAbs_FORWARD)); outer = BRepTools.OuterWire_s(forward)
                wires, small = [], False
                it = TopoDS_Iterator(forward)
                while it.More():
                    w = it.Value(); it.Next()
                    if w.ShapeType() == TopAbs_WIRE and not w.IsSame(outer) and extent(w) < detail * 1.42: small = True
                    else: wires.append(w)
                if small:
                    new = forward.EmptyCopied()
                    for w in wires: build.Add(new, w)
                    face = TopoDS.Face_s(new.Oriented(face.Orientation()))
            build.Add(out, face)
        yield size, out


def surfaces(shape, tolerance, angle):
    """The triangles of every face, and every edge with the angle between its faces."""
    from OCP.BRepMesh import BRepMesh_IncrementalMesh
    from OCP.IMeshTools import IMeshTools_Parameters
    from OCP.Message import Message_ProgressRange
    from OCP.BRepTools import BRepTools
    from OCP.BRep import BRep_Tool
    from OCP.TopLoc import TopLoc_Location
    from OCP.TopExp import TopExp_Explorer, TopExp
    from OCP.TopAbs import TopAbs_FACE, TopAbs_EDGE, TopAbs_REVERSED
    from OCP.TopoDS import TopoDS
    from OCP.TopTools import TopTools_IndexedDataMapOfShapeListOfShape
    p = IMeshTools_Parameters(); p.Deflection = tolerance; p.Angle = angle; p.InternalVerticesMode = False; p.ControlSurfaceDeflection = False
    BRepTools.Clean_s(shape); BRepMesh_IncrementalMesh(shape, p, Message_ProgressRange())
    faces, sign = [], {}
    xyz = lambda p: (p.X(), p.Y(), p.Z())
    it = TopExp_Explorer(shape, TopAbs_FACE)
    while it.More():
        f = TopoDS.Face_s(it.Current()); it.Next()
        loc = TopLoc_Location(); tri = BRep_Tool.Triangulation_s(f, loc)
        if tri is None: continue
        if not tri.HasNormals(): tri.ComputeNormals()
        t = loc.Transformation(); n = range(1, tri.NbNodes() + 1)
        P = np.array([xyz(tri.Node(i).Transformed(t)) for i in n]); N = np.array([xyz(tri.Normal(i).Transformed(t)) for i in n])
        T = np.array([tri.Triangle(i).Get() for i in range(1, tri.NbTriangles() + 1)], int).reshape(-1, 3) - 1
        if f.Orientation() == TopAbs_REVERSED: T = T[:, ::-1]
        if not len(T): continue
        g = np.cross(P[T[:, 1]] - P[T[:, 0]], P[T[:, 2]] - P[T[:, 0]])
        k = -1.0 if (g * N[T[:, 0]]).sum() < 0 else 1.0
        sign[hash(f)] = k
        faces.append((P, N * k, T))
    joined = TopTools_IndexedDataMapOfShapeListOfShape(); TopExp.MapShapesAndAncestors_s(shape, TopAbs_EDGE, TopAbs_FACE, joined)
    edges = []
    for i in range(1, joined.Extent() + 1):
        e = TopoDS.Edge_s(joined.FindKey(i))
        if BRep_Tool.Degenerated_s(e): continue
        fs = [TopoDS.Face_s(x) for x in joined.FindFromIndex(i)]
        if len(fs) == 2 and fs[0].IsSame(fs[1]): continue               # the seam of a cylinder
        points, normals = None, []
        for f in fs[:2]:
            loc = TopLoc_Location(); tri = BRep_Tool.Triangulation_s(f, loc)
            poly = tri and BRep_Tool.PolygonOnTriangulation_s(e, tri, loc)
            if not poly: continue
            t = loc.Transformation(); ids = [poly.Node(k) for k in range(1, poly.NbNodes() + 1)]
            if points is None: points = np.array([xyz(tri.Node(k).Transformed(t)) for k in ids])
            normals.append(np.array([xyz(tri.Normal(k).Transformed(t)) for k in ids]) * sign.get(hash(f), 1.0))
        if points is None: continue
        angle = 180.0
        if len(normals) == 2 and len(normals[0]) == len(normals[1]):
            angle = float(np.degrees(np.arccos(np.median(np.clip((normals[0] * normals[1]).sum(1), -1, 1)))))
        edges.append((points, angle))
    return faces, edges


def chain_sizes(edges):
    """How large the line is that an edge belongs to: edges that go on smoothly in each other count as one."""
    from scipy.sparse import coo_matrix
    from scipy.sparse.csgraph import connected_components
    ends = np.array([[e[0], e[-1]] for e in edges]).reshape(-1, 3)
    _, at = weld(ends, .02)
    dirs = []
    for e in edges:
        for d in (e[0] - e[1], e[-1] - e[-2]): dirs.append(d / max(np.linalg.norm(d), 1e-9))
    dirs = np.array(dirs); meet = {}
    for i, k in enumerate(at): meet.setdefault(k, []).append(i)
    r, c = [], []
    for ids in meet.values():
        d = dirs[ids] @ dirs[ids].T
        for x in range(len(ids)):
            y = int(np.argmin(d[x]))
            if d[x, y] < -.9: r.append(ids[x] // 2); c.append(ids[y] // 2)
    lab = connected_components(coo_matrix((np.ones(len(r)), (r, c)), shape=(len(edges),) * 2), directed=False)[1]
    size = np.zeros(len(edges))
    for l in np.unique(lab):
        m = np.flatnonzero(lab == l); q = np.concatenate([edges[i] for i in m]); size[m] = np.linalg.norm(q.max(0) - q.min(0))
    return size


def thin(line, tolerance):
    """Drops the points of a line that lie on it anyway."""
    if len(line) < 3: return line
    a, d = line[0], line[-1] - line[0]; l = np.linalg.norm(d)
    off = np.linalg.norm(line - a, axis=1) if l < 1e-9 else np.linalg.norm(np.cross(line - a, d / l), axis=1)
    i = int(np.argmax(off))
    if off[i] < tolerance: return line[[0, -1]]
    return np.concatenate([thin(line[:i + 1], tolerance)[:-1], thin(line[i:], tolerance)])


def decimate(V, F, keep, smooth=False):
    import vtk, warnings
    warnings.simplefilter("ignore", DeprecationWarning)
    from vtk.util import numpy_support as ns
    pd = vtk.vtkPolyData(); pts = vtk.vtkPoints(); pts.SetData(ns.numpy_to_vtk(V.copy(), deep=True)); pd.SetPoints(pts)
    cells = vtk.vtkCellArray(); c = np.hstack([np.full((len(F), 1), 3), F]).astype(np.int64)
    cells.SetCells(len(F), ns.numpy_to_vtkIdTypeArray(c.ravel(), deep=True)); pd.SetPolys(cells)
    q = vtk.vtkQuadricDecimation(); q.SetTargetReduction(1 - keep / len(F)); q.VolumePreservationOn()
    if smooth:
        s = vtk.vtkWindowedSincPolyDataFilter(); s.SetInputData(pd); s.SetNumberOfIterations(60); s.SetPassBand(.012); s.NonManifoldSmoothingOn(); s.NormalizeCoordinatesOn()
        q.SetInputConnection(s.GetOutputPort())
    else: q.SetInputData(pd)
    q.Update(); o = q.GetOutput()
    return ns.vtk_to_numpy(o.GetPoints().GetData()).astype(float), ns.vtk_to_numpy(o.GetPolys().GetData()).reshape(-1, 4)[:, 1:]


def curved(P, N, T, size):
    """The triangles of a curved face that can carry a piece of its outline."""
    n = N[T]
    m = np.minimum(np.minimum((n[:, 0] * n[:, 1]).sum(1), (n[:, 0] * n[:, 2]).sum(1)), (n[:, 1] * n[:, 2]).sum(1)) < .9998
    return [(P[t], N[t], size) for t in T[m]]


def part(job):
    from OCP.BRepTools import BRepTools
    from OCP.BRep import BRep_Builder
    from OCP.TopoDS import TopoDS_Shape
    work, name = job
    index, _, body, detail, tolerance, angle = PARTS[name]
    shape = TopoDS_Shape(); BRepTools.Read_s(shape, os.path.join(work, f"{index}.brep"), BRep_Builder())
    fills, contour, lines = [], [], []
    for size, solid in simplified(shape, body, detail):
        faces, edges = surfaces(solid, tolerance, angle)
        if not faces: continue
        for P, N, T in faces:
            s = np.linalg.norm(P.max(0) - P.min(0))
            if s >= detail * 1.5 and np.min(N @ N[0]) < .985: contour += curved(P, N, T, s)
        sharp = [p for p, a in edges if a >= CREASE]
        for p, s in zip(sharp, chain_sizes(sharp) if sharp else []):
            if s < detail: continue
            p = thin(p, .02 + min(s, 60) * .0015)
            lines += [(a, b, s) for a, b in zip(p[:-1], p[1:])]
        fill = np.concatenate([P[T] for P, _, T in faces])
        keep = int(60 + 26 * size / detail)                      # it only hides what is behind, so a rough shape will do
        if len(fill) > keep:
            first, inv = weld(fill.reshape(-1, 3), .01); V, F = fill.reshape(-1, 3)[first], inv.reshape(-1, 3)
            F = F[(F[:, 0] != F[:, 1]) & (F[:, 1] != F[:, 2]) & (F[:, 0] != F[:, 2])]
            V, F = decimate(V, F, keep); fill = V[F]
        fills.append(fill)
    return name, np.concatenate(fills), contour, lines


# ---------------------------------------------------------------- arm and straps, which are meshes

def soft(path, keep):
    b = open(path, "rb").read(); n = struct.unpack("<I", b[80:84])[0]
    P = np.frombuffer(b, np.dtype([("n", "<3f4"), ("v", "<9f4"), ("a", "<u2")]), n, 84)["v"].reshape(-1, 3).astype(float)
    first, inv = weld(P, .01); V, F = P[first], inv.reshape(-1, 3)
    F = F[(F[:, 0] != F[:, 1]) & (F[:, 1] != F[:, 2]) & (F[:, 0] != F[:, 2])]
    if keep and keep < len(F): V, F = decimate(V, F, keep, smooth=True)
    n = np.cross(V[F[:, 1]] - V[F[:, 0]], V[F[:, 2]] - V[F[:, 0]]); N = np.zeros_like(V)
    for k in range(3): np.add.at(N, F[:, k], n)
    N /= np.maximum(np.linalg.norm(N, axis=1, keepdims=True), 1e-9)
    return V[F], curved(V, N, F, 400.0), []


# ---------------------------------------------------------------- the file

def write(out, parts):
    """
    Little-endian, every block padded to 4 bytes: "TSG2", how many parts, vertices, triangle corners, edges and curved
    triangles; per part 76 bytes (id in 12 bytes, move, low corner, high corner, first vertex, first and number of
    corners, edges, curved triangles); then the positions, the corners (numbered within the part), the edges, the curved triangles.
    """
    scale = 100                                                   # positions in 0.01 mm
    vb, ib, eb, cb, table = [], [], [], [], []
    nv = ni = ne = nc = 0
    for name, move, fill, contour, lines in parts:
        u, index = np.unique(np.round(fill.reshape(-1, 3) * scale).astype(np.int32), axis=0, return_inverse=True)
        assert len(u) < 65536 and np.abs(u).max() < 32768, name
        t = index.reshape(-1, 3); t = t[(t[:, 0] != t[:, 1]) & (t[:, 1] != t[:, 2]) & (t[:, 0] != t[:, 2])]
        e = np.zeros(len(lines), np.dtype([("a", "<i2", 3), ("b", "<i2", 3), ("size", "<u2"), ("pad", "<u2")]))
        for k, (a, b, s) in enumerate(lines): e[k] = np.round(a * scale), np.round(b * scale), min(65535, round(s * 100)), 0
        c = np.zeros(len(contour), np.dtype([("p", "<i2", (3, 3)), ("n", "i1", (3, 3)), ("pad", "u1"), ("size", "<u2")]))
        for k, (P, N, s) in enumerate(contour): c[k] = np.round(P * scale), np.round(N * 127), 0, min(65535, round(s * 100))
        table.append(struct.pack("<12s9f7I", name.encode(), *move, *(u.min(0) / scale), *(u.max(0) / scale), nv, ni, t.size, ne, len(e), nc, len(c)))
        vb.append(u.astype("<i2")); ib.append(t.ravel().astype("<u2")); eb.append(e); cb.append(c)
        nv += len(u); ni += t.size; ne += len(e); nc += len(c)
        print(f"{name:9} triangles {len(t):6} edges {len(e):6} curved {len(c):6}")
    head = struct.pack("<4s5I", b"TSG2", len(parts), nv, ni, ne, nc)
    blob = b"".join(x + b"\0" * (-len(x) % 4) for x in (head, *table, *(np.concatenate(b).tobytes() for b in (vb, ib, eb, cb))))
    open(out, "wb").write(blob)
    print(f"{ni // 3} triangles, {ne} edges, {nc} curved, {len(blob) / 1e3:.0f} kB, {len(zlib.compress(blob, 9)) / 1e3:.0f} kB in the APK")


def main():
    a = argparse.ArgumentParser()
    for n in ("step", "straps", "arm", "out"): a.add_argument("--" + n, required=True)
    a.add_argument("--work", default="glove_model_work"); a.add_argument("--only", default="")
    a = a.parse_args()
    os.makedirs(a.work, exist_ok=True)
    if not os.path.exists(os.path.join(a.work, "names.json")): split(a.step, a.work)
    with ProcessPoolExecutor(4) as pool: made = {n: rest for n, *rest in pool.map(part, [(a.work, n) for n in PARTS])}
    parts = [(n, PARTS[n][1], *made[n]) for n in PARTS]
    parts.append(("arm", [0, 0, 0], *soft(a.arm, ARM_TRIANGLES)))
    for i, s in enumerate(STRAPS): parts.append((f"strap{i + 1}", [0, 0, 0], *soft(os.path.join(a.straps, s + ".stl"), STRAP_TRIANGLES)))
    write(a.out, parts)


if __name__ == "__main__": main()
