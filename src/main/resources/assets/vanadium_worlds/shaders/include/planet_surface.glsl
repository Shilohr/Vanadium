// Shared by Photon and Complementary. Matches PlanetSurfaceMesh's stitched triangles and RGBA8 atlas.
#ifndef VANADIUM_SURFACE
#define VANADIUM_SURFACE
uniform sampler2D vanadium_planetColor;
uniform int vanadium_surfaceReady;
const int csPages = 256, csNodes = 17, csWidth = 1536, csSlots = 90, csHeader = 307;
bool csReady() { return vanadium_surfaceReady != 0 && textureSize(vanadium_planetTex, 0) == ivec2(csWidth, csHeader + 1); }
float csFloat(ivec2 at) {
    uvec4 bytes = uvec4(floor(texelFetch(vanadium_planetTex, at, 0) * 255.0 + 0.5));
    return uintBitsToFloat(bytes.r | (bytes.g << 8u) | (bytes.b << 16u) | (bytes.a << 24u));
}
float csMaximum() { return csReady() ? csFloat(ivec2(0, csHeader)) : 0.0; }
struct CsCell { int face; ivec2 at; vec2 uv; vec2 lo; float stepSize; };
CsCell csCell(vec3 p) {
    vec3 a = abs(p);
    float m = max(max(a.x, a.y), max(a.z, 1e-12));
    int face = a.x >= a.y && a.x >= a.z ? (p.x < 0.0 ? 1 : 0)
        : a.y >= a.z ? (p.y < 0.0 ? 3 : 2) : (p.z < 0.0 ? 5 : 4);
    vec2 uv = (face < 2 ? p.yz : face < 4 ? p.xz : p.xy) / m * 0.5 + 0.5;
    ivec2 page = clamp(ivec2(floor(uv * 256.0)), ivec2(0), ivec2(255));
    ivec3 tag = ivec3(floor(texelFetch(vanadium_planetTex, ivec2(face * 256 + page.x, page.y), 0).rgb * 255.0 + 0.5));
    int slot = tag.r + 256 * tag.g;
    float count = exp2(float(tag.b));
    vec2 tile = min(floor(uv * count), vec2(count - 1.0));
    vec2 grid = clamp((uv * count - tile) * 16.0, vec2(0.0), vec2(16.0));
    ivec2 cell = min(ivec2(floor(grid)), ivec2(15));
    return CsCell(face, ivec2(slot % csSlots, slot / csSlots) * csNodes + ivec2(0, csPages) + cell,
        grid - vec2(cell), (tile + vec2(cell) / 16.0) * (2.0 / count) - 1.0, 2.0 / (count * 16.0));
}
vec3 csDirection(int face, vec2 uv) {
    float side = (face & 1) == 0 ? 1.0 : -1.0;
    return face < 2 ? vec3(side, uv) : face < 4 ? vec3(uv.x, side, uv.y) : vec3(uv, side);
}
vec4 csRadii(CsCell cell) {
    return vec4(csFloat(cell.at), csFloat(cell.at + ivec2(1, 0)),
        csFloat(cell.at + ivec2(0, 1)), csFloat(cell.at + ivec2(1)));
}
vec4 csWeights(CsCell cell) {
    vec2 uv = cell.uv;
    vec4 weights = uv.x + uv.y <= 1.0 ? vec4(1.0 - uv.x - uv.y, uv.x, uv.y, 0)
        : vec4(0, 1.0 - uv.y, 1.0 - uv.x, uv.x + uv.y - 1.0);
    return weights / csRadii(cell);
}
vec3 csColor(vec3 p) {
    if (!csReady()) return vec3(0.25);
    CsCell cell = csCell(p);
    ivec2 at = cell.at - ivec2(0, csPages);
    vec4 w = csWeights(cell);
    return (texelFetch(vanadium_planetColor, at, 0).rgb * w.x
        + texelFetch(vanadium_planetColor, at + ivec2(1, 0), 0).rgb * w.y
        + texelFetch(vanadium_planetColor, at + ivec2(0, 1), 0).rgb * w.z
        + texelFetch(vanadium_planetColor, at + ivec2(1), 0).rgb * w.w) / dot(w, vec4(1));
}
float csFlag(vec3 p, int flag) {
    if (!csReady()) return 0.0;
    CsCell cell = csCell(p);
    ivec2 at = cell.at - ivec2(0, csPages);
    ivec4 flags = ivec4(floor(vec4(texelFetch(vanadium_planetColor, at, 0).a,
        texelFetch(vanadium_planetColor, at + ivec2(1, 0), 0).a,
        texelFetch(vanadium_planetColor, at + ivec2(0, 1), 0).a,
        texelFetch(vanadium_planetColor, at + ivec2(1), 0).a) * 255.0 + 0.5));
    vec4 w = csWeights(cell);
    return dot(vec4((flags & ivec4(flag)) / flag), w) / dot(w, vec4(1));
}
float csCold(vec3 p) { return csFlag(p, 4); }
float csLand(vec3 p) { return 1.0 - csFlag(p, 2); }
void csPoints(CsCell cell, out vec3 a, out vec3 b, out vec3 c, out vec3 d) {
    vec4 r = csRadii(cell);
    a = csDirection(cell.face, cell.lo) * r.x;
    b = csDirection(cell.face, cell.lo + vec2(cell.stepSize, 0)) * r.y;
    c = csDirection(cell.face, cell.lo + vec2(0, cell.stepSize)) * r.z;
    d = csDirection(cell.face, cell.lo + cell.stepSize) * r.w;
}
vec3 csNormal(vec3 p) {
    if (!csReady()) return normalize(p);
    CsCell cell = csCell(p);
    vec3 a, b, c, d;
    csPoints(cell, a, b, c, d);
    vec3 n = normalize(cell.uv.x + cell.uv.y <= 1.0 ? cross(b - a, c - a) : cross(c - d, b - d));
    return dot(n, p) < 0.0 ? -n : n;
}
float csTriangle(vec3 o, vec3 ray, vec3 a, vec3 b, vec3 c, float start, float limit) {
    // Shear into the ray's dominant-axis plane. Testing small 2D edge functions avoids
    // cancellation between large cross products on distant, nearly tangent triangles.
    vec3 direction = abs(ray);
    int z = direction.x >= direction.y && direction.x >= direction.z ? 0 : direction.y >= direction.z ? 1 : 2;
    int x = (z + 1) % 3, y = (x + 1) % 3;
    vec2 shear = vec2(ray[x], ray[y]) / ray[z];
    a -= o; b -= o; c -= o;
    vec2 av = vec2(a[x], a[y]) - shear * a[z];
    vec2 bv = vec2(b[x], b[y]) - shear * b[z];
    vec2 cv = vec2(c[x], c[y]) - shear * c[z];
    vec3 edges = vec3(bv.x * cv.y - bv.y * cv.x, cv.x * av.y - cv.y * av.x, av.x * bv.y - av.y * bv.x);
    float area = dot(edges, vec3(1));
    if (abs(area) < 1e-12) return limit;
    vec3 weights = edges / area;
    float t = dot(weights, vec3(a[z], b[z], c[z])) / ray[z];
    return all(greaterThanEqual(weights, vec3(-1e-5))) && t >= start - 0.01 && t < limit ? max(t, start) : limit;
}
float csHit(vec3 o, vec3 ray, float limit) {
    if (!csReady()) return limit;
    float highest = csMaximum();
    vec3 safeRay = mix(vec3(1e-12), ray, greaterThan(abs(ray), vec3(1e-12)));
    vec3 t0 = (-vec3(highest) - o) / safeRay, t1 = (vec3(highest) - o) / safeRay;
    vec3 nearT = min(t0, t1), farT = max(t0, t1);
    float t = max(0.0, max(nearT.x, max(nearT.y, nearT.z)));
    float end = min(limit, min(farT.x, min(farT.y, farT.z)));
    if (t > end) return limit;
    float epsilon = max(0.001, highest * 2e-6);
    // A near-horizon ray can cross several hundred refined cells before reaching distant terrain.
    // Near downward rays still exit at their first hit; keep the grazing traversal bounded.
    for (int i = 0; i < 1024; ++i) {
        vec3 p = o + (t + epsilon) * ray;
        CsCell cell = csCell(p);
        vec3 a, b, c, d;
        csPoints(cell, a, b, c, d);
        float hit = min(csTriangle(o, ray, a, b, c, t, limit), csTriangle(o, ray, d, c, b, t, limit));
        if (hit < limit) return hit;
        int axis = cell.face / 2;
        float side = (cell.face & 1) == 0 ? 1.0 : -1.0;
        vec2 otherP = cell.face < 2 ? p.yz : cell.face < 4 ? p.xz : p.xy;
        vec2 otherD = cell.face < 2 ? ray.yz : cell.face < 4 ? ray.xz : ray.xy;
        float next = end - t;
        for (int edge = 0; edge < 4; ++edge) {
            int k = edge / 2;
            float border = cell.lo[k] + float(edge & 1) * cell.stepSize;
            float denom = otherD[k] - border * side * ray[axis];
            float delta = -(otherP[k] - border * side * p[axis]) / (abs(denom) < 1e-12 ? 1e-12 : denom);
            // Cell selection can round back across an edge already passed by a fraction of
            // an ulp. Advance through that outgoing edge instead of skipping its neighbour.
            bool outgoing = (edge & 1) == 0 ? denom < -1e-12 : denom > 1e-12;
            if (outgoing) next = min(next, max(0.0, delta));
        }
        t += max(next + epsilon, epsilon);
        if (t >= end) break;
    }
    return limit;
}
#endif
