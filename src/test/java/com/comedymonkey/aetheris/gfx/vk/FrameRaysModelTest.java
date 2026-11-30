package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

/**
 * The changes to the frame's rays that are to give the same answers in fewer queries (docs/phases/15-cost-of-the-frames-rays.md),
 * played through on the CPU against what they replaced, over many random rays: a lamp's ray thrown down in one query
 * (blockedThrownDown); a sun ray that stops at the first glass where it is to be traced again bent (stopAtGlass); and a
 * mirrored or bounced ray that takes the first face of glass from its first meeting (meetThroughGlass's trackGlass).
 * <p>
 * A ray query is modelled as Vulkan has it: the faces along the ray are visited in an order the structure decides (here
 * random, and the same for the same query asked twice); a face outside the mask, outside the ray's stretch, or whose back
 * is met with back faces culled is not visited; an opaque face is committed without the shader being asked; any other is
 * a candidate the shader confirms, passes, or ends the query at; once a face is committed, nothing farther is visited;
 * with terminate-on-first-hit the first face committed ends the query. The rules for what counts are TracedSun.SHADER's
 * own, spelled out again here (the shader cannot run without a card); TraceShaderTest holds the shader's text to them.
 */
class FrameRaysModelTest {
	/** A face a ray can meet. */
	record Face(int id, double t, boolean shape, boolean twoSided, int kind, boolean solidHere, boolean glass, boolean lava, boolean ownLight, boolean back,
		double colour) {
		/** Whether the structure marks it opaque (the terrain's solid geometry; every set of shapes). */
		boolean opaque() {
			return shape || kind == SOLID;
		}

		/** metThere: 1 solid, 2 a face of glass, 0 a hole. */
		int what() {
			if (shape || kind == SOLID)
				return 1;
			if (kind == TINTS)
				return 2;
			return solidHere ? 1 : glass ? 2 : 0;
		}
	}

	static final int SOLID = 0, HOLED = 1, TINTS = 2;

	enum Action {
		PASS, CONFIRM, END
	}

	interface Candidate {
		Action at(Face face);
	}

	/** A scene along one ray, and the order the structure visits its faces in for each query asked of it. */
	static final class Scene {
		final List<Face> faces;
		final Random orders;
		final long seed;
		int queries;

		Scene(List<Face> faces, long seed) {
			this.faces = faces;
			this.seed = seed;
			this.orders = new Random(seed);
		}

		/**
		 * One query. {@code which} names the query, so that the same query asked twice visits the faces in the same order
		 * (the structure is the same and so is the ray), and different ones in orders of their own.
		 *
		 * @return the face committed, or null
		 */
		Face query(String which, double tMin, double tMax, boolean firstHit, boolean cullBack, boolean noOpaque, Predicate<Face> mask, Candidate candidate) {
			queries++;
			List<Face> order = new ArrayList<>(faces);
			java.util.Collections.shuffle(order, new Random(seed * 31 + which.hashCode()));
			Face committed = null;
			double limit = tMax;
			for (Face face : order) {
				if (!mask.test(face) || face.t() < tMin || face.t() > limit)
					continue;
				if (cullBack && face.back() && !face.twoSided())
					continue;
				Action action = !noOpaque && face.opaque() ? Action.CONFIRM : candidate.at(face);
				if (action == Action.CONFIRM) {
					committed = face;
					limit = face.t();
					if (firstHit)
						break;
				} else if (action == Action.END)
					break;
			}
			return committed;
		}
	}

	static final Predicate<Face> ALL = face -> true, TERRAIN = face -> !face.shape();

	/** A random scene of up to a dozen faces along a ray of the given reach, each kind of thing among them. */
	static Scene scene(Random random, double reach, long seed) {
		List<Face> faces = new ArrayList<>();
		int count = random.nextInt(13);
		for (int i = 0; i < count; i++) {
			boolean shape = random.nextInt(6) == 0;
			int kind = shape ? SOLID : random.nextInt(3);
			faces.add(new Face(i, random.nextDouble() * reach, shape, shape && random.nextBoolean(), kind, random.nextBoolean(), random.nextInt(3) == 0,
				random.nextInt(8) == 0, random.nextInt(6) == 0, random.nextInt(3) == 0, 0.3 + 0.7 * random.nextDouble()));
		}
		return new Scene(faces, seed);
	}

	// ---- a lamp's ray thrown down

	/** What a ray thrown down found: whether it was stopped, and what glass made of its light where it was not. */
	record DownAnswer(boolean stopped, double tint) {}

	/** As it was: everything beyond the lamp's own block, then the terrain alone within it, quads with holes not counting there. */
	static DownAnswer downBefore(Scene scene, double reach, double clear) {
		double[] tint = {1};
		boolean stopped = reach > clear && scene.query("beyond", clear, reach, true, true, false, ALL, face -> {
			// (holesCountFrom 0: every candidate beyond counts by what is there; a fluid that gives light does not stop a lamp)
			int what = face.what();
			if (what == 2)
				tint[0] *= face.colour();
			return what == 1 && !face.lava() ? Action.CONFIRM : Action.PASS;
		}) != null;
		// (holesCountFrom past the end of the stretch: no candidate counts)
		stopped = stopped || scene.query("own block", 0, clear, true, true, false, TERRAIN, face -> Action.PASS) != null;
		return new DownAnswer(stopped, stopped ? 0 : tint[0]);
	}

	/** Now: one query, every face asked about, told apart by how far along it is met (blockedThrownDown). */
	static DownAnswer downNow(Scene scene, double reach, double clear) {
		double[] tint = {1};
		boolean stopped = scene.query("thrown down", 0, reach, true, true, true, ALL, face -> {
			boolean holed = !face.shape() && (face.kind() == HOLED || face.kind() == TINTS);
			if (face.t() < clear)
				return !face.shape() && !holed ? Action.CONFIRM : Action.PASS;
			if (!holed)
				return Action.CONFIRM;
			int what = face.what();
			if (what == 2)
				tint[0] *= face.colour();
			return what == 1 && !face.lava() ? Action.CONFIRM : Action.PASS;
		}) != null;
		return new DownAnswer(stopped, stopped ? 0 : tint[0]);
	}

	@Test
	void aLampsRayThrownDownIsAnsweredInOneQueryAsItWasInTwo() {
		Random random = new Random(15);
		int lit = 0, stopped = 0, queriesBefore = 0, queriesNow = 0;
		for (int i = 0; i < 200_000; i++) {
			double reach = 0.05 + random.nextDouble() * 15, clear = Math.min(reach, 0.49 / (0.58 + 0.42 * random.nextDouble()));
			Scene before = scene(random, reach, i), now = new Scene(before.faces, i);
			DownAnswer old = downBefore(before, reach, clear), answer = downNow(now, reach, clear);
			assertEquals(old.stopped(), answer.stopped(), "stopped, ray " + i + ": " + before.faces + " reach " + reach + " clear " + clear);
			assertEquals(old.tint(), answer.tint(), 1e-12, "what glass made of the light, ray " + i);
			assertEquals(1, now.queries, "one query");
			queriesBefore += before.queries;
			queriesNow += now.queries;
			if (answer.stopped())
				stopped++;
			else
				lit++;
		}
		assertTrue(lit > 20_000 && stopped > 20_000, "both kinds of answer were tried: " + lit + " lit, " + stopped + " stopped");
		assertTrue(queriesNow < queriesBefore);
	}

	@Test
	void aLampsRayThatGetsThroughCostOneQueryWhereItCostTwo() {
		// nothing in the way, or only what does not count: the lamp's own model, holes, glass
		List<Face> faces = List.of(new Face(0, 0.2, false, false, HOLED, true, false, false, true, false, 1), new Face(1, 0.3, true, false, SOLID, true, false, false,
			false, false, 1), new Face(2, 3, false, false, TINTS, false, true, false, false, false, 0.5));
		Scene before = new Scene(faces, 1), now = new Scene(faces, 1);
		assertEquals(new DownAnswer(false, 0.5), downBefore(before, 6, 0.49));
		assertEquals(new DownAnswer(false, 0.5), downNow(now, 6, 0.49));
		assertEquals(2, before.queries);
		assertEquals(1, now.queries);
	}

	// ---- a sun ray, with light to be bent

	/** What a place's sun ray found: how much arrives, the colour, and whether its later rays go bent at once. */
	record SunAnswer(double arrives, double tint, boolean viaGlass) {}

	/** blocked() towards the sun: solid things that are not a light's own stop it; glass colours it; stopAtGlass as given. */
	static double[] straight(Scene scene, boolean stopAtGlass) {
		double[] seen = {1, 0};
		Face hit = scene.query("towards the sun", 0, 1024, true, false, false, ALL, face -> {
			int what = face.what();
			if (what == 2) {
				seen[0] *= face.colour();
				seen[1] = 1;
			}
			if (what == 1 && !face.ownLight())
				return Action.CONFIRM;
			return stopAtGlass && seen[1] > 0 ? Action.END : Action.PASS;
		});
		return new double[] {hit != null ? 0 : 1, seen[0], seen[1]};
	}

	/** The bent way, as an answer that depends on the scene alone (its geometry is tested in TraceShaderTest): -1 where it cannot be followed. */
	static double[] bent(Scene scene) {
		scene.queries += 3;
		Random random = new Random(scene.seed * 7 + 3);
		return new double[] {random.nextInt(3) - 1, 0.2 + 0.8 * random.nextDouble()};
	}

	static SunAnswer sunBefore(Scene scene) {
		double[] first = straight(scene, false);
		double arrives = first[0], tint = first[1];
		boolean viaGlass = false;
		if (first[2] > 0) {
			viaGlass = true;
			double[] way = bent(scene);
			if (way[0] >= 0) {
				arrives = way[0];
				tint = way[1];
			}
		}
		return new SunAnswer(arrives, tint, viaGlass);
	}

	static SunAnswer sunNow(Scene scene) {
		double[] first = straight(scene, true);
		double arrives = first[0], tint = first[1];
		boolean viaGlass = false;
		if (first[2] > 0) {
			viaGlass = true;
			double[] way = bent(scene);
			if (way[0] >= 0) {
				arrives = way[0];
				tint = way[1];
			} else {
				double[] again = straight(scene, false);
				arrives = again[0];
				tint = again[1];
			}
		}
		return new SunAnswer(arrives, tint, viaGlass);
	}

	@Test
	void aSunRayThatStopsAtTheFirstGlassGivesTheAnswerItGaveGoingOn() {
		Random random = new Random(16);
		int viaGlass = 0;
		for (int i = 0; i < 200_000; i++) {
			Scene before = scene(random, 1024, i), now = new Scene(before.faces, i);
			SunAnswer old = sunBefore(before), answer = sunNow(now);
			assertEquals(old.viaGlass(), answer.viaGlass(), "ray " + i);
			assertEquals(old.arrives(), answer.arrives(), "ray " + i + ": " + before.faces);
			assertEquals(old.tint(), answer.tint(), 1e-12, "ray " + i);
			if (answer.viaGlass())
				viaGlass++;
		}
		assertTrue(viaGlass > 20_000, "glass was met often enough to tell: " + viaGlass);
	}

	// ---- a mirrored or bounced ray through glass

	/** What meet found: the face, or null; and whether it met glass, the nearest glass it passed, and whether it met a shape first. */
	record Meeting(Face hit, boolean glassMet, Face nearestGlass, boolean shapeMet) {}

	/** meet: the nearest solid thing the mask allows, through holes and glass; a shape met first, the terrain asked again just beyond. */
	static Meeting meet(Scene scene, String which, double reach, Predicate<Face> mask) {
		boolean[] glassMet = {false};
		Face[] nearestGlass = {null};
		Candidate candidate = face -> {
			int what = face.what();
			if (what == 1)
				return Action.CONFIRM;
			if (what == 2) {
				glassMet[0] = true;
				if (nearestGlass[0] == null || face.t() < nearestGlass[0].t())
					nearestGlass[0] = face;
			}
			return Action.PASS;
		};
		Face hit = scene.query(which, 0, reach, false, false, false, mask, candidate);
		boolean shapeMet = false;
		if (hit != null && hit.shape()) {
			shapeMet = true;
			Face terrain = scene.query(which + ", the terrain again", 0, hit.t() + 0.02, false, false, false, TERRAIN, candidate);
			if (terrain != null)
				hit = terrain;
		}
		return new Meeting(hit, glassMet[0], nearestGlass[0], shapeMet);
	}

	/** firstMet: the nearest of the terrain's solid things and faces of glass. */
	static Face firstMet(Scene scene, double reach) {
		return scene.query("first met", 0, reach, false, false, false, TERRAIN, face -> face.what() != 0 ? Action.CONFIRM : Action.PASS);
	}

	/** How meetThroughGlass's first step comes out: what was met is the answer, or nothing, or the way goes on through this face of glass. */
	record Through(String how, Face face) {}

	static Through throughBefore(Scene scene, double reach, Predicate<Face> mask) {
		Meeting met = meet(scene, "meet", reach, mask);
		if (!met.glassMet())
			return new Through("met", met.hit());
		Face first = firstMet(scene, reach);
		double ahead = first == null ? reach : first.t();
		if (met.hit() != null && met.hit().t() < ahead)
			return new Through("met", met.hit());
		if (first == null)
			return new Through("nothing", null);
		if (first.what() == 1)
			return new Through("met", meet(scene, "meet", reach, mask).hit());
		return new Through("through", first);
	}

	static Through throughNow(Scene scene, double reach, Predicate<Face> mask) {
		Meeting met = meet(scene, "meet", reach, mask);
		if (!met.glassMet())
			return new Through("met", met.hit());
		boolean known = !met.shapeMet();
		if (known && !(met.nearestGlass().t() < (met.hit() != null ? met.hit().t() : reach)))
			return new Through("met", met.hit());
		Face first = known ? met.nearestGlass() : firstMet(scene, reach);
		double ahead = first == null ? reach : first.t();
		if (met.hit() != null && met.hit().t() < ahead)
			return new Through("met", met.hit());
		if (first == null)
			return new Through("nothing", null);
		if (first.what() == 1)
			return new Through("met", meet(scene, "meet", reach, mask).hit());
		return new Through("through", first);
	}

	@Test
	void aMirroredRayTakesItsFirstFaceOfGlassFromItsFirstMeetingAndFindsWhatItFoundBefore() {
		Random random = new Random(17);
		int through = 0, behind = 0, queriesBefore = 0, queriesNow = 0;
		for (int i = 0; i < 200_000; i++) {
			double reach = random.nextBoolean() ? 256 : 48;
			Predicate<Face> mask = reach == 256 ? ALL : TERRAIN;
			Scene before = scene(random, reach, i), now = new Scene(before.faces, i);
			Through old = throughBefore(before, reach, mask), answer = throughNow(now, reach, mask);
			assertEquals(old, answer, "ray " + i + ": " + before.faces);
			queriesBefore += before.queries;
			queriesNow += now.queries;
			if (answer.how().equals("through"))
				through++;
			else if (now.queries < before.queries && answer.how().equals("met"))
				behind++;
		}
		assertTrue(through > 10_000 && behind > 10_000, "both savings were tried: " + through + " through glass, " + behind + " with glass beyond what was met");
		assertTrue(queriesNow < queriesBefore, queriesNow + " queries now against " + queriesBefore);
	}
}
