package dev.vanadium.client.render;

import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.space.CelestialSystem.Body;
import dev.vanadium.worldgen.PlanetSurface;
import dev.vanadium.worldgen.PlanetSurface.Key;
import dev.vanadium.worldgen.PlanetSurface.Tile;
import dev.vanadium.worldgen.PlanetSurfaceMesh;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.concurrent.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.LoggerFactory;

/** Screen-space adaptive orbital surface. A single worker prepares both the mesh and the shader atlas atomically. */
public final class PlanetView {
	static final RenderPipeline PIPELINE = RenderPipelines.register(
		RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("vanadium_worlds", "pipeline/planet"))
			.withVertexShader(Identifier.fromNamespaceAndPath("vanadium_worlds", "core/planet"))
			.withFragmentShader(Identifier.fromNamespaceAndPath("vanadium_worlds", "core/planet"))
			.withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).build());
	public static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("vanadium_worlds", "dynamic/planet");
	public static final Identifier COLOR_TEXTURE = Identifier.fromNamespaceAndPath("vanadium_worlds", "dynamic/planet_color");
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Vanadium orbital mesh");
		thread.setDaemon(true);
		return thread;
	});
	private static final Map<String, Surface> surfaces = new HashMap<>();
	private static @Nullable DynamicTexture texture, colorTexture;
	private static PlanetSurfaceMesh.Built atlas;
	private static String atlasBody;
	private static int revision;

	private PlanetView() {}
	public static int revision() { return revision; }
	public static boolean atlasReady() {
		return CelestialView.active() && atlas != null && CelestialView.atmosphereBody().id().equals(atlasBody);
	}
	private static @Nullable Surface surface(String id) {
		var existing = surfaces.get(id);
		if (existing != null) return existing;
		double radius;
		if (id.equals("home")) {
			var layout = SeamLayout.clientPlanet();
			if (layout == null) return null;
			radius = layout.radius;
		}
		else if (CelestialView.system() instanceof dev.vanadium.space.DynamicCelestialSystem dynamic
			&& dynamic.simulation().body(id) != null && dynamic.simulation().body(id).definition.landable())
			radius = dynamic.simulation().body(id).radius();
		else return null;
		var result = new Surface(Body.of(id), radius);
		surfaces.put(id, result);
		return result;
	}
	public static void load(byte[] bytes) {
		var view = surface("home");
		if (view == null || bytes.length != 6 * PlanetSurface.TILE_BYTES) return;
		for (int face = 0; face < 6; face++) {
			Key key = new Key(face, 0, 0, 0);
			view.tiles.put(key, Tile.decode(key.id(), Arrays.copyOfRange(bytes, face * PlanetSurface.TILE_BYTES, (face + 1) * PlanetSurface.TILE_BYTES)));
			view.stale.add(key);
		}
	}
	public static void tile(String body, int id, byte[] bytes) {
		// Responses can arrive after their body was evicted by a later frame.
		// Only prepare/load choose retained surfaces; late packets cannot revive one.
		var view = surfaces.get(body);
		if (view == null) return;
		try {
			Tile tile = Tile.decode(id, bytes);
			view.tiles.put(tile.key, tile); view.requested.remove(tile.key); view.stale.remove(tile.key);
		} catch (IllegalArgumentException e) { LoggerFactory.getLogger("vanadium").warn("Invalid orbital surface tile", e); }
	}
	public static void invalidate(String body, int[] ids) {
		var view = surfaces.get(body);
		if (view == null) return;
		for (int id : ids) {
			Key key = Key.of(id);
			if (view.tiles.containsKey(key)) view.stale.add(key);
			view.requested.remove(key);
		}
	}
	public static void clear() {
		for (var view : surfaces.values()) view.close();
		surfaces.clear(); atlas = null; atlasBody = null; revision++;
		if (texture != null) Minecraft.getInstance().getTextureManager().release(TEXTURE);
		if (colorTexture != null) Minecraft.getInstance().getTextureManager().release(COLOR_TEXTURE);
		texture = colorTexture = null;
	}
	// CubeSky.extract prepares uploads before any render pass is open.
	static @Nullable GpuBuffer mesh(Body body) { var view = surfaces.get(body.id()); return view == null ? null : view.mesh; }
	static int faceStart(Body body, int face) { return surfaces.get(body.id()).current.starts()[face]; }
	static int faceCount(Body body, int face) { return surfaces.get(body.id()).current.counts()[face]; }

	static void prepare() {
		if (!CelestialView.active()) return;
		var system = CelestialView.system();
		var bodies = new ArrayList<>(system.bodies());
		bodies.sort(Comparator.comparingDouble(b -> CelestialView.bodyFromScene(b).getTranslation(new org.joml.Vector3f()).lengthSquared()
			/ Math.max(1, (double) system.radius(b) * system.radius(b))));
		Set<String> retained = new HashSet<>();
		// The shader's selected atmosphere must not be evicted by the significance budget.
		String atmosphere = CelestialView.atmosphereBody().id();
		var primary = surface(atmosphere);
		if (primary != null) { retained.add(atmosphere); primary.prepare(); }
		for (var body : bodies) {
			if (retained.size() >= 8) break;
			if (retained.contains(body.id())) continue;
			var view = surface(body.id());
			if (view != null) { retained.add(body.id()); view.prepare(); }
		}
		surfaces.entrySet().removeIf(entry -> {
			if (retained.contains(entry.getKey())) return false;
			entry.getValue().close(); return true;
		});
		if (primary == null || primary.current == null) {
			if (atlas != null || atlasBody != null) { atlas = null; atlasBody = null; revision++; }
		} else if (primary.current != atlas || !atmosphere.equals(atlasBody)) {
			uploadAtlas(primary.current);
			atlas = primary.current; atlasBody = atmosphere; revision++;
		}
	}

	private static final class Surface {
		final Body body;
		final double radius;
		final LinkedHashMap<Key, Tile> tiles = new LinkedHashMap<>(256, 0.75F, true);
		final Set<Key> requested = new HashSet<>(), stale = new HashSet<>();
		List<Tile> selected = List.of();
		CompletableFuture<PlanetSurfaceMesh.Built> pending;
		PlanetSurfaceMesh.Built current;
		GpuBuffer mesh;
		long nextSelection;
		Surface(Body body, double radius) { this.body = body; this.radius = radius; }
		void close() {
			if (mesh != null && !mesh.isClosed()) mesh.close();
			mesh = null;
			if (pending != null) pending.cancel(false);
		}
		void prepare() {
		if (pending != null && pending.isDone()) {
			try {
				var result = pending.join();
				upload(result);
			} catch (CompletionException e) { LoggerFactory.getLogger("vanadium").error("Orbital mesh failed", e); }
			pending = null;
		}
		long now = System.nanoTime();
		if (now < nextSelection) return;
		nextSelection = now + 250_000_000L;
		if (tiles.size() < 6) {
			var roots = new ArrayList<Integer>();
			for (int f = 0; f < 6; f++) if (!tiles.containsKey(new Key(f, 0, 0, 0))) roots.add(new Key(f, 0, 0, 0).id());
			ClientPlayNetworking.send(new CubeNetworking.SurfaceRequestPayload(body.id(), roots.stream().mapToInt(Integer::intValue).toArray()));
			return;
		}
		Minecraft client = Minecraft.getInstance();
		var camera = CelestialView.bodyFromScene(body).getTranslation(new org.joml.Vector3f());
		double projection = client.getWindow().getHeight() / (2 * Math.tan(Math.toRadians(client.options.fov().get()) * 0.5));
		var selection = PlanetSurfaceMesh.select(tiles, radius, new Vec3(camera), projection,
			selected.stream().map(tile -> tile.key).toList());
		Set<Key> pinned = new HashSet<>();
		for (Key leaf : selection.leaves()) {
			for (Key key = leaf; ; key = key.parent()) {
				pinned.add(key);
				if (key.level() == 0) break;
			}
		}
		List<Key> need = new ArrayList<>(stale.stream().filter(pinned::contains).sorted(Comparator.comparingInt(Key::id)).toList());
		need.addAll(selection.missing());
		List<Key> send = need.stream().distinct().limit(32).toList();
		boolean hadRequests = !requested.isEmpty();
		requested.clear();
		if ((!send.isEmpty() || hadRequests) && ClientPlayNetworking.canSend(CubeNetworking.SurfaceRequestPayload.TYPE)) {
			ClientPlayNetworking.send(new CubeNetworking.SurfaceRequestPayload(body.id(), send.stream().mapToInt(Key::id).toArray()));
			requested.addAll(send);
		}
		List<Tile> next = selection.leaves().stream().map(tiles::get).toList();
		if (pending == null && !next.isEmpty() && !next.equals(selected)) {
			selected = next;
			pending = CompletableFuture.supplyAsync(() -> PlanetSurfaceMesh.build(radius, next), WORKER);
		}
		if (tiles.size() > PlanetSurface.MAX_TILES) {
			var iterator = tiles.entrySet().iterator();
			while (tiles.size() > PlanetSurface.MAX_TILES && iterator.hasNext()) {
				Key key = iterator.next().getKey();
				if (key.level() > 0 && !pinned.contains(key) && !requested.contains(key)) {
					iterator.remove(); stale.remove(key);
				}
			}
		}
		}
		private void upload(PlanetSurfaceMesh.Built result) {
		ByteBuffer bytes = MemoryUtil.memAlloc(result.vertices().length);
		GpuBuffer next;
		try {
			bytes.put(result.vertices()).flip();
			next = RenderSystem.getDevice().createBuffer(() -> "Adaptive orbital surface", 32, bytes);
		} finally { MemoryUtil.memFree(bytes); }
		if (mesh != null && !mesh.isClosed()) mesh.close();
		mesh = next;
		current = result;
		}
	}
	private static void uploadAtlas(PlanetSurfaceMesh.Built result) {
		if (texture == null) {
			texture = new DynamicTexture(() -> "Orbital surface geometry", PlanetSurface.ATLAS_WIDTH, PlanetSurface.ATLAS_HEIGHT, false);
			colorTexture = new DynamicTexture(() -> "Orbital surface colors", PlanetSurface.ATLAS_WIDTH, PlanetSurface.ATLAS_ROWS, false);
			Minecraft.getInstance().getTextureManager().register(TEXTURE, texture);
			Minecraft.getInstance().getTextureManager().register(COLOR_TEXTURE, colorTexture);
		}
		copyAtlas(texture, result.heights());
		copyAtlas(colorTexture, result.colors());
		texture.upload(); colorTexture.upload();
	}

	private static void copyAtlas(DynamicTexture target, int[] argb) {
		// Both atlas images are tightly packed RGBA. Match NativeImage.setPixel's channel order.
		var pixels = target.getPixels().getPixelBytes().order(ByteOrder.nativeOrder()).asIntBuffer();
		for (int i = 0; i < argb.length; i++) pixels.put(i, ARGB.toABGR(argb[i]));
	}
}
