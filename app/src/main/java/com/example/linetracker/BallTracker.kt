package com.example.linetracker

import android.media.Image
import kotlin.math.*

/** 4-Gate Real-Ball Verifier & Monotonic Pitch Tracker for CPBV (44..56% X, 34..62% Y). */
class BallTracker {
    private data class Blob(val x: Float, val y: Float, val radius: Float, val pixels: Int, val quality: Float = 0f)
    data class Point(val x: Float, val y: Float, val radius: Float)
    var point: Point? = null; private set
    /** Visible but unverified blobs; never used as an automatic swing signal. */
    var candidatePoints: List<Point> = emptyList(); private set
    var provisionalPoint: Point? = null; private set
    var predictedPoint: Point? = null; private set
    var confidence = 0; private set
    var confirmed = false; private set
    private var streak = 0
    private data class Track(
        val blob: Blob, val time: Long, val vx: Float, val vy: Float,
        val prevVx: Float, val prevVy: Float, val hits: Int, val score: Float,
        val startX: Float, val startY: Float, val independent: Int = 0, val id: Long = 0, val misses: Int = 0
    )
    var debug = false
    var useOpenCv = true
    private val motion = CvMotion()
    private val filter = MotionKalman()
    var classifier: BallClassifier? = null
    var aiStatus = "BYPASSED"; private set
    private var filterId = 0L
    val engine get() = if (useOpenCv) motion.status else "legacy"
    val debugRows = StringBuilder()
    val debugTracks = StringBuilder()
    val trackId get() = activeId
    val velocityX get() = vx
    val velocityY get() = vy
    private var nextId = 0L
    private var activeId = 0L
    private var tracks = emptyList<Track>()
    private var frameIndex = 0
    private var bodyX = 0f
    private var bodyY = 0f
    private var bodyValid = false
    private var rowBytes = ByteArray(0)
    private var rgb = ByteArray(0)
    private var bgRef = ByteArray(0)
    private var previousRgb = ByteArray(0)
    private var bgKey = ""
    private var candidateTime = 0L
    var candidateCount = 0; private set
    var rawCandidateCount = 0; private set
    var contact = false; private set
    var strikeProbability = 0f; private set
    var decision = "WAIT"; private set
    var pitchId = 0L; private set
    var pitchActive = false; private set
    var pitchDecision = "WAIT"; private set
    var decisionEvent = false; private set
    var tapEtaMs: Float? = null; private set
    var depthArrival: Arrival? = null; private set
    private var previous: Blob? = null
    var launch = intArrayOf(46, 35, 54, 45)
    var batterSide = "right"
    private var cooldownUntil = 0L

    fun reset() {
        motion.reset(); filterId = 0L; arrival = null; depthArrival = null; tracks = emptyList()
        activeId = 0; finishedTrackId = 0L; aiStatus = "BYPASSED"; candidateCount = 0; rawCandidateCount = 0
        status = "대기"; frameIndex = 0; bodyValid = false; previous = null; predictedPoint = null
        confidence = 0; confirmed = false; streak = 0; movingStreak = 0; strikeVotes = 0
        candidateTime = 0L; priorMask = null; lastCandidates = emptyList(); point = null; missing = 0
        candidatePoints = emptyList(); provisionalPoint = null
        vx = 0f; vy = 0f; ax = 0f; ay = 0f; radiusRate = 0f; previousTime = 0L; locked = false
        contact = false; strikeProbability = 0f; decision = "WAIT"; pitchActive = false
        pitchDecision = "WAIT"; decisionEvent = false; tapEtaMs = null; cooldownUntil = 0L; bgKey = ""
        previousRgb = ByteArray(0)
    }

    private fun beginPitch(now: Long) {
        pitchId++
        pitchActive = true
        pitchDecision = "WAIT"
        decisionEvent = false
        locked = false
        strikeVotes = 0
        pitchStartedAt = now
    }

    private fun endPitch() {
        finishedTrackId = activeId
        pitchActive = false
        locked = false
        tapEtaMs = null
        cooldownUntil = android.os.SystemClock.elapsedRealtime() + 650L
    }

    private var priorMask: BooleanArray? = null
    private var roiKey = ""
    private var lastCropKey = ""
    var scanPixels = 0; private set
    var scanMode = "release"; private set
    data class Arrival(val ms: Float, val x: Float, val y: Float, val radius: Float)
    var arrival: Arrival? = null; private set
    var processingMs = 0f; private set
    private var spareMask = BooleanArray(0)
    private var seenBuffer = BooleanArray(0)
    private var queueBuffer = IntArray(0)
    var ax = 0f; private set
    var ay = 0f; private set
    var radiusRate = 0f; private set
    private var vx = 0f
    private var vy = 0f
    private var lastCandidates = emptyList<Blob>()
    private var previousTime = 0L
    private var missing = 0
    private var movingStreak = 0
    private var strikeVotes = 0
    private var lastTrigger = -100000L
    private var locked = false
    private var lastSeen = 0L
    private var pitchStartedAt = 0L
    private var finishedTrackId = 0L
    var count = 0; private set
    var status = "공 탐색 중"; private set

    fun process(image: Image, roi: IntArray, target: IntArray, lineMode: Boolean, now: Long): Boolean {
        val started = System.nanoTime()
        try {
            debugRows.clear(); debugTracks.clear()
            arrival = null; depthArrival = null; tapEtaMs = null; decisionEvent = false
            point = null; predictedPoint = null; candidateCount = 0; contact = false
            candidatePoints = emptyList(); provisionalPoint = null
            strikeProbability = 0f; decision = "WAIT"

            if (now < cooldownUntil) {
                status = "투구 결과 대기 중"
                return false
            }

            val w = image.width
            val h = image.height
            if (w <= 0 || h <= 0 || roi.size < 4 || target.size < 4) {
                status = "화면/좌표 오류"
                return false
            }

            val outerL = (min(roi[0], roi[2]) * w / 100).coerceIn(0, w - 1)
            val outerR = (max(roi[0], roi[2]) * w / 100).coerceIn(outerL + 1, w)
            val outerT = (min(roi[1], roi[3]) * h / 100).coerceIn(0, h - 1)
            val outerB = (max(roi[1], roi[3]) * h / 100).coerceIn(outerT + 1, h)
            val key = "$w:$h:$outerL:$outerR:$outerT:$outerB"
            if (key != roiKey) { reset(); roiKey = key }

            val sxScale = w / 2000f
            val syScale = h / 1200f
            val best = tracks.firstOrNull { it.id == activeId } ?: tracks.firstOrNull()
            // Until a pitch is confirmed, scan the entire user ROI. A wrong initial
            // hypothesis must not crop the real ball out of subsequent frames.
            val dynamicCrop = useOpenCv && motion.available && confirmed
            val wide = dynamicCrop && (frameIndex % 3 == 0 || missing >= 3 && best != null)
            val ageMs = if (best != null) (now - best.time).coerceIn(0L, 200L) else 0L
            val half = if (best != null) max(75f * sxScale * (1 shl missing.coerceIn(0, 2)), 24f * sxScale + hypot(best.vx, best.vy) * ageMs * .8f) else 0f
            val cx = if (best != null) best.blob.x + best.vx * ageMs else (launch[0] + launch[2]) * w / 200f
            val cy = if (best != null) best.blob.y + best.vy * ageMs else (launch[1] + launch[3]) * h / 200f

            val l = (if (!dynamicCrop) outerL.toFloat() else if (wide) min(880 * sxScale, cx - half) else if (best != null) cx - half else min(launch[0], launch[2]) * w / 100f).toInt().coerceIn(outerL, outerR - 1)
            val r = (if (!dynamicCrop) outerR.toFloat() else if (wide) max(1120 * sxScale, cx + half) else if (best != null) cx + half else max(launch[0], launch[2]) * w / 100f).toInt().coerceIn(l + 1, outerR)
            val t = (if (!dynamicCrop) outerT.toFloat() else if (wide) min(408 * syScale, cy - half) else if (best != null) cy - half else min(launch[1], launch[3]) * h / 100f).toInt().coerceIn(outerT, outerB - 1)
            val b = (if (!dynamicCrop) outerB.toFloat() else if (wide) max(744 * syScale, cy + half) else if (best != null) cy + half else max(launch[1], launch[3]) * h / 100f).toInt().coerceIn(t + 1, outerB)

            scanPixels = (r - l) * (b - t)
            scanMode = if (!dynamicCrop) "legacy-fixed" else if (wide) "wide" else if (best != null) "focus" else "release"
            val cropKey = "$l:$t:$r:$b"
            if (cropKey != lastCropKey) { priorMask = null; previousRgb = ByteArray(0); lastCropKey = cropKey }

            // Use step=1 in tight release window for 1px ball precision; step=2 elsewhere
            val step = if (scanMode == "release" && scanPixels <= 35000) 1 else 2
            val gw = max(1, (r - l + step - 1) / step)
            val gh = max(1, (b - t + step - 1) / step)
            val mask = if (spareMask.size == gw * gh) spareMask else BooleanArray(gw * gh)

            val plane = image.planes[0]
            if (plane.pixelStride < 3) {
                status = "지원하지 않는 캡처 포맷: pixelStride=${plane.pixelStride}"
                return false
            }
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val limit = buffer.limit()
            val rw = r - l
            val rh = b - t
            if (rgb.size != rw * rh * 3) rgb = ByteArray(rw * rh * 3)
            if (rowBytes.size != rw * pixelStride) rowBytes = ByteArray(rw * pixelStride)
            val view = buffer.duplicate()
            for (y in 0 until rh) {
                val off = (t + y) * rowStride + l * pixelStride
                val len = min(rowBytes.size, limit - off).coerceAtLeast(0)
                if (len > 0) { view.position(off); view.get(rowBytes, 0, len) }
                for (x in 0 until rw) {
                    val src = x * pixelStride
                    val dst = (y * rw + x) * 3
                    if (src + 2 < len) {
                        rgb[dst] = rowBytes[src]; rgb[dst + 1] = rowBytes[src + 1]; rgb[dst + 2] = rowBytes[src + 2]
                    } else {
                        rgb[dst] = 0; rgb[dst + 1] = 0; rgb[dst + 2] = 0
                    }
                }
            }

            // Keep a slow, stationary reference. Do not learn an active pitch into it.
            if (!pitchActive && tracks.isEmpty()) {
                if (bgKey != cropKey || bgRef.size != rgb.size) {
                    bgRef = rgb.copyOf()
                    bgKey = cropKey
                } else {
                    for (idx in rgb.indices) {
                        val curV = rgb[idx].toInt() and 255
                        val bgV = bgRef[idx].toInt() and 255
                        if (abs(curV - bgV) < 16) bgRef[idx] = ((bgV * 15 + curV) / 16).toByte()
                    }
                }
            }
            val lastFrame = previousRgb

            val floor = 125
            fun luma(px: Int, py: Int): Int {
                if (px !in l until r || py !in t until b) return 0
                val off = ((py - t) * rw + px - l) * 3
                return ((rgb[off].toInt() and 255) + (rgb[off + 1].toInt() and 255) + (rgb[off + 2].toInt() and 255)) / 3
            }

            fun bright(px: Int, py: Int): Boolean {
                if (px !in l until r || py !in t until b) return false
                val off = ((py - t) * rw + px - l) * 3
                val a = rgb[off].toInt() and 255
                val c = rgb[off + 1].toInt() and 255
                val d = rgb[off + 2].toInt() and 255
                val hi = max(a, max(c, d))
                val lo = min(a, min(c, d))
                // Keep the white core, including moderate blur; avoid bright colored UI.
                if (hi < floor + 40 || lo < floor - 10 || (hi - lo) > 95) return false
                if (bgKey == cropKey && bgRef.size == rgb.size) {
                    val da = abs(a - (bgRef[off].toInt() and 255))
                    val dc = abs(c - (bgRef[off + 1].toInt() and 255))
                    val dd = abs(d - (bgRef[off + 2].toInt() and 255))
                    val backgroundDelta = max(da, max(dc, dd))
                    if (backgroundDelta < 24) return false
                    if (lastFrame.size == rgb.size) {
                        val temporalDelta = max(abs(a - (lastFrame[off].toInt() and 255)),
                            max(abs(c - (lastFrame[off + 1].toInt() and 255)), abs(d - (lastFrame[off + 2].toInt() and 255))))
                        // Duplicate game frames are common. Strong background change
                        // preserves the ball even when two captured frames match.
                        if (temporalDelta < 14 && backgroundDelta < 52) return false
                    }
                }
                return true
            }

            val cvMotion = if (useOpenCv) motion.update(rgb, rw, rh, l, t) else null
            frameIndex++
            var brightPixels = 0
            for (y in 0 until gh) for (x in 0 until gw) {
                val px = l + x * step
                val py = t + y * step
                if (px >= r || py >= b) continue
                val isBright = bright(px, py)
                mask[y * gw + x] = isBright
                if (isBright) brightPixels++
            }

            val oldMask = priorMask
            priorMask = mask
            spareMask = oldMask ?: BooleanArray(0)
            if (seenBuffer.size != mask.size) { seenBuffer = BooleanArray(mask.size); queueBuffer = IntArray(mask.size) }
            val seen = seenBuffer; seen.fill(false)
            val queue = queueBuffer
            val coarse = ArrayList<Blob>()
            var bodySumX = 0f; var bodySumY = 0f; var bodyWeight = 0f

            for (i in mask.indices) {
                if (!mask[i] || seen[i]) continue
                var head = 0
                var tail = 1
                queue[0] = i
                seen[i] = true
                var sumX = 0L; var sumY = 0L; var changed = 0
                var minX = gw; var maxX = 0; var minY = gh; var maxY = 0
                while (head < tail) {
                    val at = queue[head++]
                    if (cvMotion != null) {
                        val mx = (at % gw) * step; val my = (at / gw) * step
                        if ((cvMotion[my * rw + mx].toInt() and 255) > 0) changed++
                    } else if (oldMask == null || (oldMask.size == mask.size && !oldMask[at])) changed++
                    val x = at % gw
                    val y = at / gw
                    sumX += x; sumY += y
                    minX = min(minX, x); maxX = max(maxX, x)
                    minY = min(minY, y); maxY = max(maxY, y)
                    if (x > 0) { val n = at - 1; if (mask[n] && !seen[n]) { seen[n] = true; queue[tail++] = n } }
                    if (x < gw - 1) { val n = at + 1; if (mask[n] && !seen[n]) { seen[n] = true; queue[tail++] = n } }
                    if (y > 0) { val n = at - gw; if (mask[n] && !seen[n]) { seen[n] = true; queue[tail++] = n } }
                    if (y < gh - 1) { val n = at + gw; if (mask[n] && !seen[n]) { seen[n] = true; queue[tail++] = n } }
                }
                val bx = l + sumX.toFloat() / tail * step
                val by = t + sumY.toFloat() / tail * step
                val maxBallArea = if (step == 1) 160 else 48
                if (tail >= maxBallArea && abs(bx - w * .5f) < w * .08f && by in h * .35f..h * .53f) {
                    bodySumX += bx * tail; bodySumY += by * tail; bodyWeight += tail
                }
                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                val motionRatio = changed.toFloat() / tail
                val smallThresh = if (step == 1) 36 else 12
                val motionOk = if (tail <= smallThresh) changed >= 1 else (changed >= 2 && motionRatio >= .15f)
                // Gate 2: Circular aspect ratio (rejects vertical batter stripes & horizontal speed text)
                val aspectRatio = max(bw, bh).toFloat() / min(bw, bh).coerceAtLeast(1)
                val circularOk = aspectRatio <= 2.2f && bw <= bh * 1.9f
                if (motionOk && circularOk && tail in 1..maxBallArea && tail.toFloat() / (bw * bh) > .32f) {
                    coarse.add(
                        Blob(
                            bx, by, max(bw, bh) * step / 2f, tail,
                            (changed.toFloat() / tail * 0.5f + tail.toFloat() / (bw * bh) * 0.5f)
                        )
                    )
                }
            }

            val newBodyX = if (bodyWeight > 0) bodySumX / bodyWeight else w * .5f
            val newBodyY = if (bodyWeight > 0) bodySumY / bodyWeight else h * .43f
            val bodyDx = if (bodyValid && bodyWeight > 0) newBodyX - bodyX else 0f
            val bodyDy = if (bodyValid && bodyWeight > 0) newBodyY - bodyY else 0f
            if (bodyWeight > 0) { bodyX = newBodyX; bodyY = newBodyY; bodyValid = true }
            rawCandidateCount = coarse.size

            val prior = previous
            val age = (now - previousTime).coerceIn(0L, 260L).toFloat()
            val scale = w / 2000f
            val expectedX = (prior?.x ?: 0f) + vx * age + 0.5f * ax * age * age
            val expectedY = (prior?.y ?: 0f) + vy * age + 0.5f * ay * age * age

            val maxBallRadius = 11f * sxScale
            val refined = coarse.asSequence().filter { it.radius <= maxBallRadius }
                .sortedByDescending { q -> q.quality - if (prior != null) min(2f, hypot(q.x - expectedX, q.y - expectedY) / max(30f, w * .06f)) else 0f }
                .take(16).plus(coarse.sortedByDescending { it.quality }.take(6).asSequence()).distinct().mapNotNull { q ->
                    val rad = ceil(q.radius + 2).toInt().coerceIn(2, 14)
                    val cx = q.x.toInt(); val cy = q.y.toInt()
                    var n = 0; var sx = 0.0; var sy = 0.0; var sw = 0.0; var edge = 0
                    for (yy in max(t, cy - rad)..min(b - 1, cy + rad)) for (xx in max(l, cx - rad)..min(r - 1, cx + rad)) {
                        if (!bright(xx, yy)) continue
                        val off = ((yy - t) * rw + xx - l) * 3
                        val weight = (min(rgb[off].toInt() and 255, min(rgb[off + 1].toInt() and 255, rgb[off + 2].toInt() and 255)) - (floor - 16)).toDouble().coerceAtLeast(1.0)
                        n++; sw += weight; sx += (xx + 0.5) * weight; sy += (yy + 0.5) * weight
                        if (abs(xx - cx) == rad || abs(yy - cy) == rad) edge++
                    }
                    if (n == 0 || edge > max(4, n / 3)) null else {
                        val rx = (sx / sw).toFloat(); val ry = (sy / sw).toFloat()
                        val rr = sqrt(n / PI).toFloat()
                        // Gate 2b: Gaussian center peak check (core must be brighter than outer ring)
                        val cLuma = luma(rx.toInt(), ry.toInt())
                        val ringOff = max(3, ceil(rr + 1.5f).toInt())
                        val ringAvg = (luma(rx.toInt() - ringOff, ry.toInt()) + luma(rx.toInt() + ringOff, ry.toInt()) +
                            luma(rx.toInt(), ry.toInt() - ringOff) + luma(rx.toInt(), ry.toInt() + ringOff)) / 4
                        if (rr > maxBallRadius || cLuma < ringAvg + 12) null
                        else Blob(rx, ry, rr, n, q.quality + ((cLuma - ringAvg) / 120f).coerceIn(0f, 0.5f))
                    }
                }.toList()

            val extra = ArrayList<Blob>()
            fun scan(cx: Int, cy: Int, rad: Int) {
                if (extra.size >= 8) return
                for (y in max(t + 2, cy - rad)..min(b - 3, cy + rad) step 1) for (x in max(l + 2, cx - rad)..min(r - 3, cx + rad) step 1) {
                    if (cvMotion != null && (cvMotion[(y - t) * rw + x - l].toInt() and 255) == 0) continue
                    if (!bright(x, y) || bright(x - 3, y) || bright(x + 3, y) || bright(x, y - 3) || bright(x, y + 3)) continue
                    if (extra.any { abs(it.x - x) < 4 && abs(it.y - y) < 4 }) continue
                    extra.add(Blob(x.toFloat(), y.toFloat(), 1.5f, 5, .65f))
                    if (extra.size >= 8) return
                }
            }
            for (q in tracks.take(3)) { val dt = (now - q.time).coerceIn(0L, 200L); scan((q.blob.x + q.vx * dt).toInt(), (q.blob.y + q.vy * dt).toInt(), 24) }
            if (tracks.isEmpty() || frameIndex % 3 == 0) scan((launch[0] + launch[2]) * w / 200, (launch[1] + launch[3]) * h / 200, 40)

            val ranked = (refined + extra).distinctBy { (it.x.toInt() / 3) * 10000 + it.y.toInt() / 3 }
                .sortedByDescending { q -> q.quality - if (prior != null) min(1f, hypot(q.x - expectedX, q.y - expectedY) / max(30f, w * .06f)) else 0f }
            // A new track may start only in the release area. Once started, include
            // observations near every surviving trajectory, not unrelated bright UI.
            val trackedCandidates = ranked.filter { q -> tracks.any { tr ->
                val dt = (now - tr.time).coerceIn(0L, 220L).toFloat()
                val reach = 24f * scale + hypot(tr.vx, tr.vy) * dt * 1.4f + dt * 1.2f * scale
                hypot(q.x - tr.blob.x - tr.vx * dt, q.y - tr.blob.y - tr.vy * dt) <= reach
            } }.take(6)
            val launchCandidates = ranked.filter { q ->
                q.x in (min(launch[0], launch[2]) * w / 100f - 12f * sxScale)..(max(launch[0], launch[2]) * w / 100f + 12f * sxScale) &&
                    q.y in (min(launch[1], launch[3]) * h / 100f)..(max(launch[1], launch[3]) * h / 100f + 40f * syScale)
            }.take(5)
            val candidates = (trackedCandidates + launchCandidates).distinct().take(8)
            candidateCount = candidates.size
            // Display only spatially plausible candidates. Do not paint all raw blobs.
            candidatePoints = candidates.take(2).map { Point(it.x, it.y, it.radius) }
            if (debug) candidates.forEach { q ->
                debugRows.append("candidate,${q.x},${q.y},${q.radius},${q.pixels},0,0,0,${q.quality},unverified\n")
            }
            var prev = previous
            val dtTrack = (now - previousTime).coerceIn(1L, 260L).toFloat()
            val next = ArrayList<Track>()
            var rejectedMotion = 0
            var rejectedShape = 0
            var rejectedLink = 0
            for (tr in tracks) {
                val dt = (now - tr.time).toFloat()
                if (dt <= 0 || dt > 220) continue
                val ex = tr.blob.x + tr.vx * dt; val ey = tr.blob.y + tr.vy * dt
                val speed = hypot(tr.vx, tr.vy)
                val gate = if (tr.hits < 2) 18f * scale + dt * 3.5f * scale
                else (32f * scale + speed * dt * 1.25f + dt * .45f * scale).coerceAtMost(200f * scale)
                val matches = candidates.mapNotNull { q ->
                    val dx = q.x - tr.blob.x; val dy = q.y - tr.blob.y; val dist = hypot(dx, dy)
                    val err = if (tr.hits < 2) dist else hypot(q.x - ex, q.y - ey)
                    val reversal = tr.hits >= 2 && hypot(tr.vx, tr.vy) * dt > 3f * scale && dx * tr.vx + dy * tr.vy < 0f
                    val radiusGate = max(3.5f * scale, tr.blob.radius * 1.25f + dt * .015f * scale)
                    // Gate 3: High-speed downward velocity filter (rejects slow pitcher/batter motion < 0.25 px/ms)
                    val stepVy = dy / dt
                    // Early release and breaking pitches can have low projected Y speed.
                    // Require net downward travel at winner selection instead.
                    val notFastDownward = dy < -3f * syScale || stepVy < -0.08f * syScale
                    // Gate 4: 3-point trajectory consistency (rejects sudden direction/speed jumps)
                    val curVx = dx / dt
                    val jitterJump = if (tr.hits >= 2) {
                        val prevSpeed = hypot(tr.vx, tr.vy).coerceAtLeast(0.1f)
                        val curSpeed = hypot(curVx, stepVy).coerceAtLeast(0.1f)
                        val cosAngle = (tr.vx * curVx + tr.vy * stepVy) / (prevSpeed * curSpeed)
                        cosAngle < 0.35f || abs(curSpeed - prevSpeed) > prevSpeed * 2f
                    } else false
                    if (dist < 2f * scale || err > gate || abs(q.radius - tr.blob.radius) > radiusGate || reversal || notFastDownward || jitterJump) {
                        when {
                            notFastDownward || reversal || jitterJump -> rejectedMotion++
                            abs(q.radius - tr.blob.radius) > radiusGate -> rejectedShape++
                            else -> rejectedLink++
                        }
                        null
                    }
                    else {
                        val progress = hypot(q.x - tr.startX, q.y - tr.startY)
                        val separation = hypot(q.x - bodyX, q.y - bodyY)
                        val relative = hypot(dx - bodyDx, dy - bodyDy)
                        val independent = if (relative > 4f * scale) tr.independent + 1 else (tr.independent - 1).coerceAtLeast(0)
                        val bodyPenalty = if (bodyValid && separation < 42f * scale) 22f else 0f
                        val score = (tr.score * .70f + q.quality * 12f + 18f - err / gate * 14f + min(18f, progress / scale * .3f) + min(12f, independent * 4f) - bodyPenalty).coerceIn(0f, 100f)
                        Track(q, now, curVx, stepVy, tr.vx, tr.vy, tr.hits + 1, score, tr.startX, tr.startY, independent, tr.id, 0)
                    }
                }.sortedByDescending { it.score }.take(2)
                next.addAll(matches)
                if (matches.isEmpty() && tr.misses < 4) {
                    val projected = tr.blob.copy(x = ex.coerceIn(outerL.toFloat(), (outerR - 1).toFloat()), y = ey.coerceIn(outerT.toFloat(), (outerB - 1).toFloat()))
                    next.add(tr.copy(blob = projected, time = now, score = (tr.score - 8f).coerceAtLeast(0f), misses = tr.misses + 1))
                }
            }
            val releaseMaxY = min(h * 0.54f, max(launch[1], launch[3]) * h / 100f + 40f * syScale)
            for (q in launchCandidates) {
                if (q.x in min(launch[0], launch[2]) * w / 100f..max(launch[0], launch[2]) * w / 100f &&
                    q.y in min(launch[1], launch[3]) * h / 100f..releaseMaxY &&
                    (!bodyValid || hypot(q.x - bodyX, q.y - bodyY) > 20f * scale)
                ) {
                    next.add(Track(q, now, 0f, 0f, 0f, 0f, 1, q.quality * 15f, q.x, q.y, id = ++nextId, misses = 0))
                }
            }
            tracks = next.sortedByDescending { it.score }.distinctBy { Triple(it.blob.x.toInt() / 4, it.blob.y.toInt() / 4, it.hits.coerceAtMost(3)) }.take(8)

            val guardMargin = (outerR - outerL) * 0.10f
            fun plausible(tr: Track) : Boolean {
                val dxTotal = abs(tr.blob.x - tr.startX)
                val dyTotal = tr.blob.y - tr.startY
                val batterClear = if (batterSide == "left") tr.blob.x <= (outerR - guardMargin) else tr.blob.x >= (outerL + guardMargin)
                return tr.time == now && tr.misses == 0 && tr.hits >= 2 && tr.independent >= 1 &&
                    batterClear && dyTotal >= 12f * syScale && dyTotal >= dxTotal * .65f &&
                    tr.vy >= .08f * syScale && tr.score >= 38f &&
                    (!bodyValid || hypot(tr.blob.x - bodyX, tr.blob.y - bodyY) > 24f * scale)
            }
            val eligible = tracks.filter(::plausible)
            val winner = eligible.filter { it.id == activeId }.maxByOrNull { it.score }
                ?: if (pitchActive) null else eligible.maxByOrNull { it.score }

            val selected = winner?.blob
            provisionalPoint = tracks.firstOrNull { it.misses == 0 && it.hits >= 2 &&
                it.blob.y - it.startY >= 10f * syScale && it.vy >= .10f * syScale
            }?.blob?.let { Point(it.x, it.y, it.radius) }
            if (winner != null) {
                if (activeId != winner.id) {
                    // A new hypothesis starts its own history; never join two balls.
                    activeId = winner.id; previous = null; prev = null; previousTime = 0L
                    movingStreak = 0; filterId = 0L; vx = 0f; vy = 0f; ax = 0f; ay = 0f
                }
                confidence = winner.score.toInt().coerceIn(0, 100)
            }
            aiStatus = "BYPASSED"
            candidateTime = now
            lastCandidates = candidates

            if (selected == null) {
                missing++
                if (prev != null && confirmed && missing <= 4 && now - lastSeen <= 220L) {
                    val dt = (now - previousTime).toFloat()
                    predictedPoint = Point(
                        (prev.x + vx * dt + 0.5f * ax * dt * dt).coerceIn(0f, w - 1f),
                        (prev.y + vy * dt + 0.5f * ay * dt * dt).coerceIn(0f, h - 1f),
                        (prev.radius + radiusRate * dt).coerceAtLeast(0.5f)
                    )
                    confidence = (confidence - 8).coerceAtLeast(0)
                    status = "예측 위치 · 누락 $missing · 신뢰 $confidence"
                    return false
                }
                if (now - lastSeen >= 220L || missing > 4 || (prev == null && missing >= 3)) {
                    activeId = 0L; previous = null; previousTime = 0L; vx = 0f; vy = 0f; ax = 0f; ay = 0f
                    radiusRate = 0f; streak = 0; movingStreak = 0; confirmed = false; confidence = 0
                }
                if (pitchActive && (now - lastSeen >= 240L || now - pitchStartedAt > 950L)) endPitch()
                status = when {
                    brightPixels == 0 -> "공 미검출: 밝은 픽셀 0"
                    candidates.isEmpty() -> "공 미검출: 밝은 픽셀 $brightPixels, 후보 0"
                    else -> "공 후보 ${candidates.size} / 연결실패 속도·방향 $rejectedMotion 크기 $rejectedShape 거리 $rejectedLink / 궤적 ${tracks.maxOfOrNull { it.hits } ?: 0}"
                }
                return false
            }

            if (pitchActive && (
                    now - pitchStartedAt > 950L ||
                    (now - pitchStartedAt > 280L && (selected.y - winner.startY) < 35f * syScale) ||
                    (selected.y < winner.startY - 4f * syScale)
                )
            ) {
                endPitch()
                activeId = 0L
                confirmed = false
                return false
            }

            streak = winner.hits
            val observedSpeed = if (prev != null && previousTime > 0L) {
                hypot(selected.x - prev.x, selected.y - prev.y) / (now - previousTime).coerceAtLeast(1L).toFloat()
            } else hypot(winner.vx, winner.vy)
            val movingDownNow = (prev == null || (selected.y - prev.y) >= 2.5f * syScale) && observedSpeed >= .25f
            movingStreak = if (movingDownNow) movingStreak + 1 else 0
            // Candidate display is intentionally permissive. Actions remain gated
            // by a longer, stronger, consistently downward observation.
            confirmed = streak >= 4 && movingStreak >= 3 && winner.score >= 60f &&
                selected.y - winner.startY >= 38f * syScale && winner.vy >= .18f * syScale &&
                (!bodyValid || hypot(selected.x - bodyX, selected.y - bodyY) > 32f * scale)
            if (confirmed && !pitchActive && activeId != 0L && activeId != finishedTrackId) beginPitch(now)

            point = Point(selected.x, selected.y, selected.radius)
            missing = 0
            lastSeen = now

            val tl = min(target[0], target[2]) * w / 100f
            val tr = max(target[0], target[2]) * w / 100f
            val tt = min(target[1], target[3]) * h / 100f
            val tb = max(target[1], target[3]) * h / 100f
            val plateY = tt + (tb - tt) * 0.58f

            fun touchesPlate(q: Blob): Boolean {
                val nearX = q.x.coerceIn(tl, tr)
                val nearY = q.y.coerceIn(plateY, tb)
                return hypot(q.x - nearX, q.y - nearY) <= q.radius
            }

            var crossed = false
            val dt = now - previousTime
            if (prev != null && dt in 1..160 && hypot(selected.x - prev.x, selected.y - prev.y) < max(30f, dt * 4f)) {
                if (!touchesPlate(prev)) {
                    for (k in 1..8) {
                        val f = k / 8f
                        val interp = Blob(
                            prev.x + (selected.x - prev.x) * f,
                            prev.y + (selected.y - prev.y) * f,
                            selected.radius, selected.pixels
                        )
                        if (touchesPlate(interp)) { crossed = true; break }
                    }
                }
            }
            val traveledDown = (selected.y - winner.startY) >= 90f * syScale
            contact = confirmed && streak >= 3 && traveledDown && (touchesPlate(selected) || crossed)

            if (prev != null && dt in 1..120) {
                val nx = (selected.x - prev.x) / dtTrack; val ny = (selected.y - prev.y) / dtTrack
                ax = .8f * ax + .2f * ((nx - vx) / dtTrack).coerceIn(-.08f, .08f)
                ay = .8f * ay + .2f * ((ny - vy) / dtTrack).coerceIn(-.08f, .08f)
                val measuredRadiusRate = ((selected.radius - prev.radius) / dtTrack).coerceIn(-.08f, .08f)
                radiusRate = .75f * radiusRate + .25f * measuredRadiusRate
                vx = .35f * vx + .65f * nx; vy = .35f * vy + .65f * ny
            } else {
                ax = 0f; ay = 0f; radiusRate = 0f; vx = winner.vx; vy = winner.vy
            }

            if (filterId != winner.id || dt !in 1..120) {
                filter.reset(selected.x, selected.y, vx, vy); filterId = winner.id
            } else {
                filter.update(selected.x, selected.y, dt.toFloat())
                vx = filter.vx; vy = filter.vy
                ax = (.6f * ax + .4f * filter.ax).coerceIn(-.04f, .04f)
                ay = (.6f * ay + .4f * filter.ay).coerceIn(-.04f, .04f)
            }

            val previewMs = (1000f / 30f).coerceAtLeast(16f)
            predictedPoint = Point(
                (selected.x + vx * previewMs + .5f * ax * previewMs * previewMs).coerceIn(0f, w - 1f),
                (selected.y + vy * previewMs + .5f * ay * previewMs * previewMs).coerceIn(0f, h - 1f),
                (selected.radius + radiusRate * previewMs).coerceAtLeast(.5f)
            )

            if (confirmed && prev != null && dt in 1..100 && !contact && vy > .22f * syScale) {
                for (ms in 2..300 step 2) {
                    val f = ms.toFloat()
                    val x = selected.x + vx * f + .5f * ax * f * f
                    val y = selected.y + vy * f + .5f * ay * f * f
                    val rad = (selected.radius + radiusRate * f).coerceAtLeast(.5f)
                    if (!x.isFinite() || !y.isFinite() || x !in 0f..w.toFloat() || y !in 0f..h.toFloat()) break
                    if (hypot(x - x.coerceIn(tl, tr), y - y.coerceIn(plateY, tb)) <= rad) {
                        arrival = Arrival(f, x, y, rad); break
                    }
                }
            }

            val minDimension = min(w, h).toFloat()
            val targetRadius = (min(tr - tl, tb - tt) * .045f).coerceIn(minDimension * .003f, minDimension * .020f)
            if (confirmed && movingStreak >= 2 && radiusRate > .002f && selected.radius < targetRadius) {
                val depthMs = (targetRadius - selected.radius) / radiusRate
                if (depthMs in 4f..300f) {
                    val x = selected.x + vx * depthMs + .5f * ax * depthMs * depthMs
                    val y = selected.y + vy * depthMs + .5f * ay * depthMs * depthMs
                    if (x.isFinite() && y.isFinite() && x in 0f..w.toFloat() && y in 0f..h.toFloat()) {
                        depthArrival = Arrival(depthMs, x, y, targetRadius)
                    }
                }
            }

            val marginX = selected.radius * 0.25f
            val marginY = selected.radius * 0.25f
            fun inSafeZone(x: Float, y: Float) = x in (tl - marginX)..(tr + marginX) && y in (tt - marginY)..(tb + marginY)
            val geometricArrival = arrival
            val depth = depthArrival
            val forecast = if (depth != null && depth.x in (tl - selected.radius)..(tr + selected.radius) && depth.y in (plateY - selected.radius)..(tb + selected.radius)) depth else geometricArrival
            arrival = forecast

            val passedZone = vy > .05f && (selected.y - selected.radius > tb)
            val minHitRadius = minDimension * .0015f
            val maxHitRadius = minDimension * .030f
            val radiusValid = forecast?.radius?.let { it in minHitRadius..maxHitRadius } ?: (selected.radius in minHitRadius..maxHitRadius)
            val safeContact = contact && inSafeZone(selected.x, selected.y) && radiusValid
            val safeForecast = forecast != null && inSafeZone(forecast.x, forecast.y) && radiusValid

            strikeProbability = when {
                safeContact -> 1f
                safeForecast -> if (depth != null && forecast === depth) .94f else .90f
                forecast != null -> .65f
                passedZone -> 0f
                confirmed -> .15f
                else -> 0f
            }
            decision = when {
                safeContact || safeForecast -> "STRIKE"
                forecast != null -> "BORDERLINE"
                passedZone -> "BALL"
                else -> "WAIT"
            }
            strikeVotes = if (decision == "STRIKE") (strikeVotes + 1).coerceAtMost(3) else 0

            if (pitchActive && pitchDecision == "WAIT" && streak >= 3) {
                val validForecast = forecast != null && forecast.ms in 15f..220f
                if (decision == "STRIKE" && (safeContact || validForecast)) {
                    pitchDecision = "STRIKE"; decisionEvent = true; locked = true; lastTrigger = now; count++
                } else if (decision == "BALL" && passedZone) {
                    pitchDecision = "BALL"; decisionEvent = true; locked = true
                }
            }

            tapEtaMs = if (pitchActive && pitchDecision == "STRIKE") {
                when {
                    safeContact -> 15f
                    safeForecast && forecast != null && forecast.ms in 15f..220f -> forecast.ms
                    else -> null
                }
            } else null

            val trigger = confirmed && pitchActive && pitchDecision == "STRIKE" && tapEtaMs != null
            previous = selected
            previousTime = now
            if (trigger) {
                status = if (safeContact) "진짜 공 타격 확정 #$pitchId" else "진짜 공 타격 예약 #$pitchId · ${tapEtaMs?.toInt()}ms"
            } else {
                status = "진짜 공 추적 (${selected.x.toInt()}, ${selected.y.toInt()}) · ${if (pitchDecision != "WAIT") pitchDecision else decision} · 신뢰 $confidence · ${if (confirmed) "확정" else "검증"}"
            }
            if (passedZone && pitchActive && pitchDecision == "BALL" && now - pitchStartedAt > 120L) endPitch()
            return trigger
        } finally {
            if (previousRgb.size != rgb.size) previousRgb = ByteArray(rgb.size)
            rgb.copyInto(previousRgb)
            processingMs = (System.nanoTime() - started) / 1_000_000f
        }
    }
}
