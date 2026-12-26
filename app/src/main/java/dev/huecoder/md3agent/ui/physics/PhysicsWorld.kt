package dev.huecoder.md3agent.ui.physics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class Material(val restitution: Double, val friction: Double, val density: Double = 1.0) {
    companion object {
        val Soft = Material(restitution = 0.35, friction = 0.6)
        val Bouncy = Material(restitution = 0.5, friction = 0.4)
        val Grippy = Material(restitution = 0.25, friction = 0.9)
    }
}

data class Impact(val first: Body, val second: Body, val point: Offset, val speed: Float)

data class Spring(val frequency: Double, val damping: Double, val maxForcePerKilogram: Double) {
    companion object {
        val Grab = Spring(frequency = 6.0, damping = 0.7, maxForcePerKilogram = 1_500.0)
    }
}

internal sealed interface FixtureShape {
    class Circle(val radius: Double) : FixtureShape
    class Poly(val localVertices: Array<Vec2>) : FixtureShape
}

internal class Fixture(val shape: FixtureShape, val density: Double, val friction: Double, val restitution: Double)

internal class Vec2(var x: Double, var y: Double) {
    fun dot(other: Vec2): Double = x * other.x + y * other.y
    fun cross(other: Vec2): Double = x * other.y - y * other.x
}

class Body internal constructor() {
    class Transform {
        var translationX: Double = 0.0
        var translationY: Double = 0.0
        var rotationAngle: Double = 0.0
    }

    class MassData {
        var mass: Double = 0.0
        var invMass: Double = 0.0
        var inertia: Double = 0.0
        var invInertia: Double = 0.0
        var isInfinite: Boolean = false
        var lockRotation: Boolean = false
    }

    val transform = Transform()
    val mass = MassData()
    internal val fixtures = ArrayList<Fixture>()
    internal var localCenter = Vec2(0.0, 0.0)
    internal var worldCenter = Vec2(0.0, 0.0)
    internal var vx = 0.0
    internal var vy = 0.0
    var angularVelocity: Double = 0.0
    var linearDamping: Double = 0.0
    internal var torqueAccum = 0.0
    internal var forceX = 0.0
    internal var forceY = 0.0
    internal var bullet = false
    internal var cosA = 1.0
    internal var sinA = 0.0

    fun applyTorque(torque: Double) {
        torqueAccum += torque
    }

    internal fun rotate(angle: Double, pivot: Vec2? = null) {
        if (pivot != null) {
            val dx = transform.translationX - pivot.x
            val dy = transform.translationY - pivot.y
            val c = cos(angle)
            val s = sin(angle)
            transform.translationX = pivot.x + dx * c - dy * s
            transform.translationY = pivot.y + dx * s + dy * c
        }
        transform.rotationAngle += angle
        syncTrig()
        syncWorldCenter()
    }

    internal fun syncTrig() {
        cosA = cos(transform.rotationAngle)
        sinA = sin(transform.rotationAngle)
    }

    internal fun syncWorldCenter() {
        worldCenter.x = transform.translationX + localCenter.x * cosA - localCenter.y * sinA
        worldCenter.y = transform.translationY + localCenter.x * sinA + localCenter.y * cosA
    }

    internal fun toWorld(lx: Double, ly: Double): Vec2 = Vec2(
        transform.translationX + lx * cosA - ly * sinA,
        transform.translationY + lx * sinA + ly * cosA,
    )

    internal fun toLocal(wx: Double, wy: Double): Vec2 {
        val dx = wx - transform.translationX
        val dy = wy - transform.translationY
        return Vec2(dx * cosA + dy * sinA, -dx * sinA + dy * cosA)
    }

    internal fun computeMass(isStatic: Boolean, lockRotation: Boolean) {
        mass.lockRotation = lockRotation
        if (isStatic) {
            mass.isInfinite = true
            mass.mass = 0.0
            mass.invMass = 0.0
            mass.inertia = 0.0
            mass.invInertia = 0.0
            localCenter = Vec2(0.0, 0.0)
            syncWorldCenter()
            return
        }
        mass.isInfinite = false
        var totalMass = 0.0
        var totalInertia = 0.0
        var cx = 0.0
        var cy = 0.0
        for (fixture in fixtures) {
            when (val s = fixture.shape) {
                is FixtureShape.Circle -> {
                    val m = fixture.density * Math.PI * s.radius * s.radius
                    totalMass += m
                    totalInertia += 0.5 * m * s.radius * s.radius
                }
                is FixtureShape.Poly -> {
                    val v = s.localVertices
                    var area2 = 0.0
                    var pcx = 0.0
                    var pcy = 0.0
                    var iner = 0.0
                    for (i in v.indices) {
                        val a = v[i]
                        val b = v[(i + 1) % v.size]
                        val cross = a.cross(b)
                        area2 += cross
                        pcx += (a.x + b.x) * cross
                        pcy += (a.y + b.y) * cross
                        iner += cross * (a.dot(a) + a.dot(b) + b.dot(b))
                    }
                    val area = abs(area2) * 0.5
                    if (area > 1e-10) {
                        val m = fixture.density * area
                        val fx = pcx / (3.0 * area2)
                        val fy = pcy / (3.0 * area2)
                        totalMass += m
                        cx += fx * m
                        cy += fy * m
                        totalInertia += fixture.density * abs(iner) / 12.0
                    }
                }
            }
        }
        if (totalMass <= 1e-10) totalMass = 1.0
        if (totalInertia <= 1e-10) totalInertia = 0.5
        localCenter = Vec2(cx / totalMass, cy / totalMass)
        mass.mass = totalMass
        mass.invMass = 1.0 / totalMass
        if (lockRotation) {
            mass.inertia = 0.0
            mass.invInertia = 0.0
        } else {
            mass.inertia = totalInertia
            mass.invInertia = 1.0 / totalInertia
        }
        syncWorldCenter()
    }

    internal fun containsWorld(wx: Double, wy: Double): Boolean {
        val local = toLocal(wx, wy)
        return fixtures.any { fixture ->
            when (val s = fixture.shape) {
                is FixtureShape.Circle -> local.x * local.x + local.y * local.y <= s.radius * s.radius
                is FixtureShape.Poly -> pointInConvex(local, s.localVertices)
            }
        }
    }

    private fun pointInConvex(p: Vec2, v: Array<Vec2>): Boolean {
        var pos = 0
        var neg = 0
        for (i in v.indices) {
            val a = v[i]
            val b = v[(i + 1) % v.size]
            val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
            if (cross > 1e-9) pos++
            if (cross < -1e-9) neg++
            if (pos > 0 && neg > 0) return false
        }
        return true
    }
}

class PhysicsWorld(private val pixelsPerMeter: Float, gravity: Double = CARTOON_GRAVITY, private val stepSeconds: Double = DEFAULT_STEP_SECONDS) {
    val gravityPixels: Float = (gravity * pixelsPerMeter).toFloat()

    private var gx = 0.0
    private var gy = gravity
    private val bodies = ArrayList<Body>()
    private val grabs = ArrayList<Grab>()
    private val activeContacts = HashSet<Long>()
    private var onImpact: (Impact) -> Unit = {}
    private var accumulator = 0.0

    fun pointGravity(direction: Offset) {
        val length = direction.getDistance().takeIf { it > 0f } ?: return
        val strength = gravityPixels / pixelsPerMeter / length
        gx = (direction.x * strength).toDouble()
        gy = (direction.y * strength).toDouble()
    }

    fun bodyAt(point: Offset): Body? {
        val wx = point.x.meters
        val wy = point.y.meters
        return bodies.lastOrNull { !it.mass.isInfinite && it.containsWorld(wx, wy) }
    }

    fun onImpact(listener: (Impact) -> Unit) {
        onImpact = listener
    }

    fun addWall(rect: Rect, material: Material = Material.Soft): Body = Body().apply {
        val hw = rect.width.meters * 0.5
        val hh = rect.height.meters * 0.5
        val verts = arrayOf(Vec2(-hw, -hh), Vec2(hw, -hh), Vec2(hw, hh), Vec2(-hw, hh))
        fixtures += Fixture(FixtureShape.Poly(verts), 1.0, material.friction, material.restitution)
        transform.translationX = rect.center.x.meters
        transform.translationY = rect.center.y.meters
        syncTrig()
        computeMass(isStatic = true, lockRotation = false)
        bodies += this
    }

    fun addBall(center: Offset, radius: Float, material: Material): Body = Body().apply {
        fixtures += Fixture(FixtureShape.Circle(radius.meters), material.density, material.friction, material.restitution)
        transform.translationX = center.x.meters
        transform.translationY = center.y.meters
        syncTrig()
        computeMass(isStatic = false, lockRotation = false)
        bodies += this
    }

    fun addHull(center: Offset, outline: List<Offset>, material: Material): Body = Body().apply {
        val hull = convexHull(outline.map { Vec2(it.x.meters, it.y.meters) })
        fixtures += Fixture(FixtureShape.Poly(hull), material.density, material.friction, material.restitution)
        transform.translationX = center.x.meters
        transform.translationY = center.y.meters
        syncTrig()
        computeMass(isStatic = false, lockRotation = false)
        bodies += this
    }

    fun addOutline(
        center: Offset,
        parts: List<List<Offset>>,
        size: Float,
        material: Material,
        isStatic: Boolean = false,
        isBullet: Boolean = false,
        lockRotation: Boolean = false,
    ): Body = Body().apply {
        bullet = isBullet
        addParts(parts, size, material)
        transform.translationX = center.x.meters
        transform.translationY = center.y.meters
        syncTrig()
        computeMass(isStatic = isStatic, lockRotation = lockRotation)
        bodies += this
    }

    fun replaceOutline(body: Body, parts: List<List<Offset>>, size: Float, material: Material) {
        val wasStatic = body.mass.isInfinite
        val wasLocked = body.mass.lockRotation
        body.fixtures.clear()
        body.addParts(parts, size, material)
        body.computeMass(isStatic = wasStatic, lockRotation = wasLocked)
    }

    fun remove(body: Body) {
        bodies.remove(body)
        grabs.removeAll { it.body === body }
    }

    fun step(seconds: Float) {
        accumulator += seconds.coerceAtMost(MAX_FRAME_SECONDS).toDouble()
        val hasBullet = bodies.any { it.bullet && !it.mass.isInfinite }
        val effectiveStep = if (hasBullet) stepSeconds * 0.25 else stepSeconds
        val maxSteps = max(1, (MAX_FRAME_SECONDS / effectiveStep).roundToInt())
        var count = 0
        while (accumulator >= effectiveStep && count < maxSteps) {
            substep(effectiveStep)
            accumulator -= effectiveStep
            count++
        }
        if (count == maxSteps) accumulator = 0.0
    }

    private fun substep(dt: Double) {
        for (grab in grabs) grab.applyForce(dt)

        for (b in bodies) {
            if (b.mass.isInfinite) continue
            b.vx += (gx + b.forceX * b.mass.invMass) * dt
            b.vy += (gy + b.forceY * b.mass.invMass) * dt
            if (b.linearDamping > 0.0) {
                val factor = (1.0 - b.linearDamping * dt).coerceAtLeast(0.0)
                b.vx *= factor
                b.vy *= factor
            }
            if (!b.mass.lockRotation) {
                b.angularVelocity += b.torqueAccum * b.mass.invInertia * dt
            }
            b.forceX = 0.0
            b.forceY = 0.0
            b.torqueAccum = 0.0

            val dx = b.vx * dt
            val dy = b.vy * dt
            val dist = hypot(dx, dy)
            val maxMove = MAX_TRANSLATION_METERS
            if (dist > maxMove) {
                val s = maxMove / dist
                b.transform.translationX += dx * s
                b.transform.translationY += dy * s
            } else {
                b.transform.translationX += dx
                b.transform.translationY += dy
            }
            if (!b.mass.lockRotation) {
                b.transform.rotationAngle += b.angularVelocity * dt
                b.syncTrig()
            }
            b.syncWorldCenter()
        }

        val currentContacts = HashSet<Long>()
        val n = bodies.size
        for (i in 0 until n) {
            val a = bodies[i]
            for (j in i + 1 until n) {
                val b = bodies[j]
                if (a.mass.isInfinite && b.mass.isInfinite) continue
                val key = pairKey(i, j)
                val manifold = detectPair(a, b) ?: continue
                currentContacts += key
                val isNew = key !in activeContacts
                resolveManifold(a, b, manifold, isNew)
            }
        }
        activeContacts.clear()
        activeContacts.addAll(currentContacts)
    }

    private fun pairKey(i: Int, j: Int): Long = (i.toLong() shl 32) or (j.toLong() and 0xffffffffL)

    private class Manifold(val nx: Double, val ny: Double, val penetration: Double, val px: Double, val py: Double, val restitution: Double, val friction: Double)

    private fun detectPair(a: Body, b: Body): Manifold? {
        var best: Manifold? = null
        for (fa in a.fixtures) {
            for (fb in b.fixtures) {
                val m = collideFixtures(a, fa, b, fb) ?: continue
                if (best == null || m.penetration > best.penetration) best = m
            }
        }
        return best
    }

    private fun collideFixtures(a: Body, fa: Fixture, b: Body, fb: Fixture): Manifold? {
        val restitution = max(fa.restitution, fb.restitution)
        val friction = sqrt(fa.friction * fb.friction)
        return when (val sa = fa.shape) {
            is FixtureShape.Circle -> when (val sb = fb.shape) {
                is FixtureShape.Circle -> circleVsCircle(a, sa, b, sb, restitution, friction)
                is FixtureShape.Poly -> circleVsPoly(a, sa, b, sb, restitution, friction, flip = false)
            }
            is FixtureShape.Poly -> when (val sb = fb.shape) {
                is FixtureShape.Circle -> circleVsPoly(b, sb, a, sa, restitution, friction, flip = true)
                is FixtureShape.Poly -> polyVsPoly(a, sa, b, sb, restitution, friction)
            }
        }
    }

    private fun circleVsCircle(a: Body, sa: FixtureShape.Circle, b: Body, sb: FixtureShape.Circle, restitution: Double, friction: Double): Manifold? {
        val dx = b.transform.translationX - a.transform.translationX
        val dy = b.transform.translationY - a.transform.translationY
        val distSq = dx * dx + dy * dy
        val rSum = sa.radius + sb.radius
        if (distSq >= rSum * rSum) return null
        val dist = sqrt(distSq)
        val nx = if (dist > 1e-8) dx / dist else 0.0
        val ny = if (dist > 1e-8) dy / dist else 1.0
        val pen = rSum - dist
        val px = a.transform.translationX + nx * sa.radius
        val py = a.transform.translationY + ny * sa.radius
        return Manifold(nx, ny, pen, px, py, restitution, friction)
    }

    private fun circleVsPoly(circleBody: Body, circle: FixtureShape.Circle, polyBody: Body, poly: FixtureShape.Poly, restitution: Double, friction: Double, flip: Boolean): Manifold? {
        val local = polyBody.toLocal(circleBody.transform.translationX, circleBody.transform.translationY)
        val v = poly.localVertices
        var maxSep = -Double.MAX_VALUE
        var edgeIndex = 0
        for (i in v.indices) {
            val a = v[i]
            val b = v[(i + 1) % v.size]
            val ex = b.x - a.x
            val ey = b.y - a.y
            val len = hypot(ex, ey)
            if (len < 1e-10) continue
            // Outward normal for CCW polygon is (ey, -ex)
            val nx = ey / len
            val ny = -ex / len
            val sep = (local.x - a.x) * nx + (local.y - a.y) * ny
            if (sep > circle.radius) return null
            if (sep > maxSep) {
                maxSep = sep
                edgeIndex = i
            }
        }
        val a = v[edgeIndex]
        val b = v[(edgeIndex + 1) % v.size]
        val ex = b.x - a.x
        val ey = b.y - a.y
        val lenSq = ex * ex + ey * ey
        val t = if (lenSq > 1e-12) (((local.x - a.x) * ex + (local.y - a.y) * ey) / lenSq).coerceIn(0.0, 1.0) else 0.0
        val closestX = a.x + ex * t
        val closestY = a.y + ey * t
        val dx = local.x - closestX
        val dy = local.y - closestY
        val distSq = dx * dx + dy * dy
        if (maxSep > 0.0 && distSq > circle.radius * circle.radius) return null
        val (lnx, lny, pen) = if (maxSep <= 0.0) {
            val len = hypot(ex, ey)
            Triple(ey / len, -ex / len, circle.radius - maxSep)
        } else {
            val dist = sqrt(distSq)
            if (dist < 1e-9) {
                val len = hypot(ex, ey)
                Triple(ey / len, -ex / len, circle.radius)
            } else {
                Triple(dx / dist, dy / dist, circle.radius - dist)
            }
        }
        val worldPt = polyBody.toWorld(closestX, closestY)
        // Normal points from circle to poly when flip=false (so negate outward poly normal)
        val wnx = lnx * polyBody.cosA - lny * polyBody.sinA
        val wny = lnx * polyBody.sinA + lny * polyBody.cosA
        return if (flip) Manifold(wnx, wny, pen, worldPt.x, worldPt.y, restitution, friction)
        else Manifold(-wnx, -wny, pen, worldPt.x, worldPt.y, restitution, friction)
    }

    private fun polyVsPoly(a: Body, sa: FixtureShape.Poly, b: Body, sb: FixtureShape.Poly, restitution: Double, friction: Double): Manifold? {
        val va = Array(sa.localVertices.size) { a.toWorld(sa.localVertices[it].x, sa.localVertices[it].y) }
        val vb = Array(sb.localVertices.size) { b.toWorld(sb.localVertices[it].x, sb.localVertices[it].y) }
        val axisA = bestSeparation(va, vb) ?: return null
        val axisB = bestSeparation(vb, va) ?: return null
        val (nx, ny, pen, contact) = if (axisA.pen <= axisB.pen) {
            val inc = deepestVertex(vb, -axisA.nx, -axisA.ny)
            val proj = projectOntoSegment(inc, axisA.p1, axisA.p2)
            val px = (inc.x + proj.x) * 0.5
            val py = (inc.y + proj.y) * 0.5
            Quad(axisA.nx, axisA.ny, axisA.pen, Vec2(px, py))
        } else {
            val inc = deepestVertex(va, -axisB.nx, -axisB.ny)
            val proj = projectOntoSegment(inc, axisB.p1, axisB.p2)
            val px = (inc.x + proj.x) * 0.5
            val py = (inc.y + proj.y) * 0.5
            Quad(-axisB.nx, -axisB.ny, axisB.pen, Vec2(px, py))
        }
        return Manifold(nx, ny, pen, contact.x, contact.y, restitution, friction)
    }

    private fun projectOntoSegment(p: Vec2, a: Vec2, b: Vec2): Vec2 {
        val ex = b.x - a.x
        val ey = b.y - a.y
        val lenSq = ex * ex + ey * ey
        if (lenSq < 1e-12) return a
        val t = (((p.x - a.x) * ex + (p.y - a.y) * ey) / lenSq).coerceIn(0.0, 1.0)
        return Vec2(a.x + ex * t, a.y + ey * t)
    }

    private class Sep(val nx: Double, val ny: Double, val pen: Double, val p1: Vec2, val p2: Vec2)
    private data class Quad(val nx: Double, val ny: Double, val pen: Double, val contact: Vec2)

    private fun bestSeparation(va: Array<Vec2>, vb: Array<Vec2>): Sep? {
        var bestPen = Double.MAX_VALUE
        var bestNx = 0.0
        var bestNy = 0.0
        var bestP1 = va[0]
        var bestP2 = va[0]
        for (i in va.indices) {
            val p1 = va[i]
            val p2 = va[(i + 1) % va.size]
            val ex = p2.x - p1.x
            val ey = p2.y - p1.y
            val len = hypot(ex, ey)
            if (len < 1e-10) continue
            val nx = ey / len
            val ny = -ex / len
            var minB = Double.MAX_VALUE
            for (v in vb) {
                val proj = v.x * nx + v.y * ny
                if (proj < minB) minB = proj
            }
            var maxA = -Double.MAX_VALUE
            for (v in va) {
                val proj = v.x * nx + v.y * ny
                if (proj > maxA) maxA = proj
            }
            val pen = maxA - minB
            if (pen <= 0.0) return null
            if (pen < bestPen) {
                bestPen = pen
                bestNx = nx
                bestNy = ny
                bestP1 = p1
                bestP2 = p2
            }
        }
        return Sep(bestNx, bestNy, bestPen, bestP1, bestP2)
    }

    private fun deepestVertex(verts: Array<Vec2>, dirX: Double, dirY: Double): Vec2 {
        var best = verts[0]
        var bestProj = best.x * dirX + best.y * dirY
        for (i in 1 until verts.size) {
            val proj = verts[i].x * dirX + verts[i].y * dirY
            if (proj > bestProj) {
                bestProj = proj
                best = verts[i]
            }
        }
        return best
    }

    private fun resolveManifold(a: Body, b: Body, m: Manifold, isNew: Boolean) {
        val invMassSum = a.mass.invMass + b.mass.invMass
        if (invMassSum <= 0.0) return

        val rax = m.px - a.worldCenter.x
        val ray = m.py - a.worldCenter.y
        val rbx = m.px - b.worldCenter.x
        val rby = m.py - b.worldCenter.y

        val rvx = (b.vx - b.angularVelocity * rby) - (a.vx - a.angularVelocity * ray)
        val rvy = (b.vy + b.angularVelocity * rbx) - (a.vy + a.angularVelocity * rax)
        val velAlongNormal = rvx * m.nx + rvy * m.ny

        if (isNew) {
            val closing = (b.vx - a.vx) * m.nx + (b.vy - a.vy) * m.ny
            onImpact(Impact(a, b, Offset((m.px * pixelsPerMeter).toFloat(), (m.py * pixelsPerMeter).toFloat()), abs(closing).toFloat() * pixelsPerMeter))
        }

        if (velAlongNormal < 0.0) {
            val raCrossN = rax * m.ny - ray * m.nx
            val rbCrossN = rbx * m.ny - rby * m.nx
            val denom = invMassSum + raCrossN * raCrossN * a.mass.invInertia + rbCrossN * rbCrossN * b.mass.invInertia
            val j = -(1.0 + m.restitution) * velAlongNormal / denom
            val ix = j * m.nx
            val iy = j * m.ny
            a.vx -= ix * a.mass.invMass
            a.vy -= iy * a.mass.invMass
            a.angularVelocity -= raCrossN * j * a.mass.invInertia
            b.vx += ix * b.mass.invMass
            b.vy += iy * b.mass.invMass
            b.angularVelocity += rbCrossN * j * b.mass.invInertia

            // Tangent friction impulse
            val txRaw = rvx - velAlongNormal * m.nx
            val tyRaw = rvy - velAlongNormal * m.ny
            val tLen = hypot(txRaw, tyRaw)
            if (tLen > 1e-8) {
                val tx = txRaw / tLen
                val ty = tyRaw / tLen
                val raCrossT = rax * ty - ray * tx
                val rbCrossT = rbx * ty - rby * tx
                val tDenom = invMassSum + raCrossT * raCrossT * a.mass.invInertia + rbCrossT * rbCrossT * b.mass.invInertia
                val jt = (-(rvx * tx + rvy * ty) / tDenom).coerceIn(-j * m.friction, j * m.friction)
                val fx = jt * tx
                val fy = jt * ty
                a.vx -= fx * a.mass.invMass
                a.vy -= fy * a.mass.invMass
                a.angularVelocity -= raCrossT * jt * a.mass.invInertia
                b.vx += fx * b.mass.invMass
                b.vy += fy * b.mass.invMass
                b.angularVelocity += rbCrossT * jt * b.mass.invInertia
            }
        }

        // Positional correction
        val slop = 0.005
        val percent = 0.45
        val corr = max(m.penetration - slop, 0.0) / invMassSum * percent
        val cx = corr * m.nx
        val cy = corr * m.ny
        if (!a.mass.isInfinite) {
            a.transform.translationX -= cx * a.mass.invMass
            a.transform.translationY -= cy * a.mass.invMass
            a.syncWorldCenter()
        }
        if (!b.mass.isInfinite) {
            b.transform.translationX += cx * b.mass.invMass
            b.transform.translationY += cy * b.mass.invMass
            b.syncWorldCenter()
        }
    }

    fun position(body: Body): Offset = Offset((body.worldCenter.x * pixelsPerMeter).toFloat(), (body.worldCenter.y * pixelsPerMeter).toFloat())

    fun origin(body: Body): Offset = Offset((body.transform.translationX * pixelsPerMeter).toFloat(), (body.transform.translationY * pixelsPerMeter).toFloat())

    fun angle(body: Body): Float = body.transform.rotationAngle.toFloat()

    fun velocity(body: Body): Offset = Offset((body.vx * pixelsPerMeter).toFloat(), (body.vy * pixelsPerMeter).toFloat())

    fun setVelocity(body: Body, pixelsPerSecond: Offset) {
        body.vx = pixelsPerSecond.x.meters
        body.vy = pixelsPerSecond.y.meters
    }

    fun moveTo(body: Body, center: Offset, angle: Double = 0.0) {
        body.transform.rotationAngle = angle
        body.transform.translationX = center.x.meters
        body.transform.translationY = center.y.meters
        body.syncTrig()
        body.syncWorldCenter()
        body.vx = 0.0
        body.vy = 0.0
        body.angularVelocity = 0.0
    }

    fun place(body: Body, center: Offset, angle: Double) {
        body.transform.rotationAngle = angle
        body.transform.translationX = center.x.meters
        body.transform.translationY = center.y.meters
        body.syncTrig()
        body.syncWorldCenter()
    }

    fun keepOnLine(body: Body, anchor: Offset, direction: Offset) {
        val offset = origin(body) - anchor
        val lateral = offset - direction * (offset.x * direction.x + offset.y * direction.y)
        body.transform.translationX -= lateral.x.meters
        body.transform.translationY -= lateral.y.meters
        body.syncWorldCenter()
        val velocity = velocity(body)
        setVelocity(body, direction * (velocity.x * direction.x + velocity.y * direction.y))
    }

    fun driveSpin(body: Body, radiansPerSecond: Double, maxAcceleration: Double) {
        val acceleration = ((radiansPerSecond - body.angularVelocity) * SPIN_RESPONSE).coerceIn(-maxAcceleration, maxAcceleration)
        body.applyTorque(acceleration * body.mass.inertia)
    }

    fun grab(body: Body, at: Offset, spring: Spring = Spring.Grab): Grab = Grab(body, at, spring).also { grabs += it }

    inner class Grab internal constructor(val body: Body, at: Offset, private val spring: Spring) {
        private var targetX = at.x.meters
        private var targetY = at.y.meters
        private val localAnchor = body.toLocal(at.x.meters, at.y.meters)

        fun moveTo(target: Offset) {
            targetX = target.x.meters
            targetY = target.y.meters
        }

        fun release() {
            grabs.remove(this)
        }

        internal fun applyForce(@Suppress("UNUSED_PARAMETER") dt: Double) {
            if (body.mass.isInfinite) return
            val anchor = body.toWorld(localAnchor.x, localAnchor.y)
            val dx = targetX - anchor.x
            val dy = targetY - anchor.y
            val rx = anchor.x - body.worldCenter.x
            val ry = anchor.y - body.worldCenter.y
            val vxAnchor = body.vx - body.angularVelocity * ry
            val vyAnchor = body.vy + body.angularVelocity * rx
            val omega = 2.0 * Math.PI * spring.frequency
            val k = body.mass.mass * omega * omega
            val c = 2.0 * body.mass.mass * spring.damping * omega
            var fx = dx * k - vxAnchor * c
            var fy = dy * k - vyAnchor * c
            val maxF = spring.maxForcePerKilogram * body.mass.mass
            val mag = hypot(fx, fy)
            if (mag > maxF && mag > 1e-9) {
                val s = maxF / mag
                fx *= s
                fy *= s
            }
            body.forceX += fx
            body.forceY += fy
            body.torqueAccum += rx * fy - ry * fx
        }
    }

    private fun Body.addParts(parts: List<List<Offset>>, size: Float, material: Material) {
        parts.forEach { part ->
            val verts = Array(part.size) { i -> Vec2((part[i].x * size).meters, (part[i].y * size).meters) }
            fixtures += Fixture(FixtureShape.Poly(verts), material.density, material.friction, material.restitution)
        }
    }

    private fun convexHull(points: List<Vec2>): Array<Vec2> {
        val sorted = points.sortedWith(compareBy({ it.x }, { it.y }))
        fun turn(a: Vec2, b: Vec2, c: Vec2) = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
        fun chain(ordered: List<Vec2>): List<Vec2> {
            val out = ArrayList<Vec2>()
            for (p in ordered) {
                while (out.size >= 2 && turn(out[out.size - 2], out.last(), p) <= 0.0) out.removeAt(out.lastIndex)
                out += p
            }
            return out.dropLast(1)
        }
        return (chain(sorted) + chain(sorted.reversed())).toTypedArray()
    }

    private val Float.meters: Double get() = (this / pixelsPerMeter).toDouble()

    private companion object {
        const val CARTOON_GRAVITY = 24.0
        const val DEFAULT_STEP_SECONDS = 1.0 / 60.0
        const val MAX_FRAME_SECONDS = 1f / 30f
        const val MAX_TRANSLATION_METERS = 4.0
        const val SPIN_RESPONSE = 8.0
    }
}
