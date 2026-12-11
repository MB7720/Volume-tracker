package com.floatcalc.app.domain

import com.floatcalc.app.domain.model.ColumnHorizontalRange
import com.floatcalc.app.domain.model.LockedVolumeColumns
import com.floatcalc.app.domain.model.OcrHeaderToken
import com.floatcalc.app.domain.model.OptionChainRowSnapshot
import com.floatcalc.app.domain.model.OptionChainSideMetrics
import com.floatcalc.app.domain.model.OptionChainSnapshot
import com.floatcalc.app.domain.model.OptionSide
import com.floatcalc.app.domain.model.RecognitionStatusState
import com.floatcalc.app.domain.model.RecognizedNumber
import com.floatcalc.app.domain.model.ScreenRect
import com.floatcalc.app.domain.model.StrikeColumnBounds
import com.floatcalc.app.domain.model.TrackedVolumeMemory
import com.floatcalc.app.domain.model.VolumeGainLogEntry
import com.floatcalc.app.domain.model.VolumeGainStarBadge
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

object OptionChainTracker {

    private val SENSITIVE_REGEX = Regex(
        """\b(otp|one\s*time\s*password|password|passwd|pin|mpin|cvv|ifsc|pan\s*card|aadhaar|account\s*(?:no|num|number|id)?|a/c|avail(?:able)?\s*bal(?:ance)?|net\s*bal(?:ance)?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val MASKED_SECRET_REGEX = Regex("""(?:\*{3,}|x{4,}\d{2,4})""", RegexOption.IGNORE_CASE)

    fun containsSensitiveText(text: String): Boolean {
        if (text.isBlank()) return false
        return SENSITIVE_REGEX.containsMatchIn(text) || MASKED_SECRET_REGEX.containsMatchIn(text)
    }

    /**
     * Parses strictly integer volumes in Indian or standard grouping (e.g., "3,37,052" -> 337052).
     * Rejects percentages (%), decimals (73.01), letters, and negative changes.
     */
    fun parseIndianVolumeInteger(rawText: String?): Long? {
        if (rawText.isNullOrBlank()) return null
        val trimmed = rawText.trim()
        if (trimmed.contains("%") || trimmed.contains(".") || trimmed.any { it.isLetter() }) return null
        if (!trimmed.matches(Regex("""[\d,\s]+"""))) return null
        val cleaned = trimmed.replace(",", "").replace(" ", "")
        return cleaned.toLongOrNull()
    }

    fun formatIndianInteger(value: Long): String {
        val sign = if (value < 0) "-" else ""
        val digits = kotlin.math.abs(value).toString()
        if (digits.length <= 3) return "$sign$digits"
        val lastThree = digits.takeLast(3)
        val prefix = digits.dropLast(3)
        val groupedPrefix = prefix.reversed().chunked(2).joinToString(",").reversed()
        return "$sign$groupedPrefix,$lastThree"
    }

    private fun normalizeStrikeKey(raw: String, numeric: BigDecimal): String {
        val cleaned = raw.replace(",", "").trim()
        return if (cleaned.matches(Regex("""\d+(?:\.\d+)?"""))) {
            if (cleaned.contains(".")) cleaned else "$cleaned.0"
        } else {
            numeric.stripTrailingZeros().toPlainString()
        }
    }

    private fun findHeaderRange(
        headers: List<OcrHeaderToken>,
        pattern: Regex,
        predicate: (Float) -> Boolean
    ): ColumnHorizontalRange? {
        val match = headers.firstOrNull { h ->
            pattern.containsMatchIn(h.text.trim()) && predicate(h.bounds.centerX)
        } ?: return null
        return ColumnHorizontalRange(match.bounds.left, match.bounds.right, match.bounds.centerX)
    }

    fun detectLockedVolumeColumns(
        headers: List<OcrHeaderToken>,
        screenWidth: Int,
        screenHeight: Int
    ): LockedVolumeColumns? {
        val strikeHdr = headers.firstOrNull {
            Regex("""\bstrike\b""", RegexOption.IGNORE_CASE).containsMatchIn(it.text.trim())
        } ?: return null

        val strikeCx = strikeHdr.bounds.centerX
        val strikeRange = ColumnHorizontalRange(strikeHdr.bounds.left, strikeHdr.bounds.right, strikeCx)
        val volRegex = Regex("""^(?:CALL\s+|PUT\s+)?VOL(?:UME)?$""", RegexOption.IGNORE_CASE)
        val callVol = findHeaderRange(headers, volRegex) { it < strikeCx }
        val putVol = findHeaderRange(headers, volRegex) { it > strikeCx }
        if (callVol == null && putVol == null) return null

        return LockedVolumeColumns(
            callVol = callVol,
            strike = strikeRange,
            putVol = putVol,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
    }

    private fun isInsideRange(cx: Float, range: ColumnHorizontalRange?, padX: Float): Boolean {
        if (range == null) return false
        return cx >= range.left - padX && cx <= range.right + padX
    }

    /**
     * Restricts recognized tokens strictly to Call Volume, Strike, and Put Volume columns.
     * Any token outside (LTP, Delta, IV, OI, Chg OI, S-Rev, notifications) is discarded.
     */
    fun filterNumbersToLockedColumns(
        numbers: List<RecognizedNumber>,
        locked: LockedVolumeColumns
    ): Pair<List<RecognizedNumber>, Int> {
        val allowed = mutableListOf<RecognizedNumber>()
        var ignored = 0
        val callPad = locked.callVol?.let { maxOf(10f, (it.right - it.left) * 0.24f) } ?: 0f
        val putPad = locked.putVol?.let { maxOf(10f, (it.right - it.left) * 0.24f) } ?: 0f
        val strikePad = maxOf(8f, (locked.strike.right - locked.strike.left) * 0.2f)

        for (n in numbers) {
            if (containsSensitiveText(n.rawText) || n.isPercentage) {
                ignored++
                continue
            }
            val cx = n.bounds.centerX
            val inStrike = isInsideRange(cx, locked.strike, strikePad)
            val inCall = isInsideRange(cx, locked.callVol, callPad)
            val inPut = isInsideRange(cx, locked.putVol, putPad)
            when {
                inStrike && n.value >= BigDecimal(100) && n.value <= BigDecimal(200000) -> allowed += n
                (inCall || inPut) && parseIndianVolumeInteger(n.rawText) != null -> allowed += n
                else -> ignored++
            }
        }
        return allowed to ignored
    }

    private fun pickTopVolumeCellNumber(
        candidates: List<RecognizedNumber>,
        col: ColumnHorizontalRange?,
        rowCenterY: Float,
        maxRowHalfH: Float
    ): RecognizedNumber? {
        if (col == null) return null
        val padX = maxOf(8f, (col.right - col.left) * 0.24f)
        return candidates.filter { n ->
            !n.isLowConfidence &&
                !n.isPercentage &&
                parseIndianVolumeInteger(n.rawText) != null &&
                n.bounds.centerX >= col.left - padX &&
                n.bounds.centerX <= col.right + padX &&
                abs(n.bounds.centerY - rowCenterY) <= maxRowHalfH
        }.minByOrNull { it.bounds.top }
    }

    fun extractSnapshot(
        numbers: List<RecognizedNumber>,
        headers: List<OcrHeaderToken>,
        lockedColumns: LockedVolumeColumns? = null,
        screenWidth: Int = 1000,
        screenHeight: Int = 600
    ): OptionChainSnapshot {
        val locked = lockedColumns ?: detectLockedVolumeColumns(headers, screenWidth, screenHeight)
            ?: return OptionChainSnapshot(
                detected = false,
                lockedColumns = null,
                rows = emptyList(),
                strikeColumn = null,
                ignoredOtherColumnTokens = numbers.size
            )

        val (allowed, ignoredCount) = filterNumbersToLockedColumns(numbers, locked)
        val strikePad = maxOf(8f, (locked.strike.right - locked.strike.left) * 0.2f)

        val strikeTokens = allowed.filter { n ->
            !n.isLowConfidence &&
                isInsideRange(n.bounds.centerX, locked.strike, strikePad) &&
                n.value >= BigDecimal(100) &&
                n.value <= BigDecimal(200000)
        }.sortedBy { it.bounds.top }

        if (strikeTokens.size < 2) {
            return OptionChainSnapshot(
                detected = false,
                lockedColumns = locked,
                rows = emptyList(),
                strikeColumn = null,
                ignoredOtherColumnTokens = ignoredCount
            )
        }

        val gaps = mutableListOf<Float>()
        for (i in 1 until strikeTokens.size) {
            val g = strikeTokens[i].bounds.centerY - strikeTokens[i - 1].bounds.centerY
            if (g in 10f..140f) gaps += g
        }
        val medianGap = if (gaps.isNotEmpty()) gaps.sorted()[gaps.size / 2] else locked.medianRowGap
        val maxRowHalfH = (medianGap * 0.44f).coerceIn(12f, 34f)

        val seenStrikes = mutableSetOf<String>()
        val rows = mutableListOf<OptionChainRowSnapshot>()

        for (sTok in strikeTokens) {
            val strikeKey = normalizeStrikeKey(sTok.rawText, sTok.value)
            if (seenStrikes.contains(strikeKey)) continue
            val rowCy = sTok.bounds.centerY

            val cVolTok = pickTopVolumeCellNumber(allowed, locked.callVol, rowCy, maxRowHalfH)
            val pVolTok = pickTopVolumeCellNumber(allowed, locked.putVol, rowCy, maxRowHalfH)

            val cVol = parseIndianVolumeInteger(cVolTok?.rawText)
            val pVol = parseIndianVolumeInteger(pVolTok?.rawText)
            if (cVol == null && pVol == null) continue

            seenStrikes.add(strikeKey)
            rows += OptionChainRowSnapshot(
                strike = strikeKey,
                strikeValue = sTok.value.toDouble(),
                strikeBounds = sTok.bounds,
                call = OptionChainSideMetrics(
                    volume = cVol,
                    volumeRaw = if (cVol != null) cVolTok?.rawText else null,
                    volumeBounds = if (cVol != null) cVolTok?.bounds else null
                ),
                put = OptionChainSideMetrics(
                    volume = pVol,
                    volumeRaw = if (pVol != null) pVolTok?.rawText else null,
                    volumeBounds = if (pVol != null) pVolTok?.bounds else null
                )
            )
        }

        val minX = minOf(locked.callVol?.left ?: locked.strike.left, locked.strike.left)
        val maxX = maxOf(locked.putVol?.right ?: locked.strike.right, locked.strike.right)
        val strikeCol = StrikeColumnBounds(
            left = locked.strike.left,
            right = locked.strike.right,
            centerX = locked.strike.centerX,
            tableLeft = minX,
            tableRight = maxX
        )

        return OptionChainSnapshot(
            detected = rows.size >= 2,
            lockedColumns = locked.copy(medianRowGap = medianGap),
            rows = rows,
            strikeColumn = strikeCol,
            ignoredOtherColumnTokens = ignoredCount
        )
    }

    data class VolumeTickResult(
        val nextState: State,
        val badges: List<VolumeGainStarBadge>,
        val newLogs: List<VolumeGainLogEntry>,
        val changed: Boolean
    )

    data class State(
        val tradeDateStr: String = "",
        val medianStrikeScale: Double? = null,
        val tickCount: Int = 0,
        /** Minimal in-memory state: strike, side, oldVolume, newVolume */
        val cells: Map<String, TrackedVolumeMemory> = emptyMap(),
        val pendingAbnormal: Map<String, Long> = emptyMap(),
        val latestStars: Map<String, VolumeGainStarBadge> = emptyMap(),
        val logs: List<VolumeGainLogEntry> = emptyList()
    )

    private fun rankPositiveGains(items: List<Pair<String, Long>>): Map<String, Int> {
        val map = mutableMapOf<String, Int>()
        val positives = items.filter { it.second > 0L }
        if (positives.isEmpty()) return map
        val uniq = positives.map { it.second }.distinct().sortedDescending()
        val t1 = uniq.getOrNull(0)
        val t2 = uniq.getOrNull(1)
        val t3 = uniq.getOrNull(2)
        for ((k, g) in positives) {
            map[k] = when (g) {
                t1 -> 3
                t2 -> 2
                t3 -> 1
                else -> 0
            }
        }
        return map
    }

    private fun starsText(stars: Int): String = when (stars) {
        3 -> "***"
        2 -> "**"
        1 -> "*"
        else -> ""
    }

    fun computeVolumeGainTick(
        prev: State,
        snapshot: OptionChainSnapshot,
        tradeDateStr: String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    ): VolumeTickResult {
        if (!snapshot.detected || snapshot.rows.isEmpty()) {
            return VolumeTickResult(prev, emptyList(), emptyList(), changed = false)
        }
        val sortedStrikes = snapshot.rows.map { it.strikeValue }.sorted()
        val medianStrike = sortedStrikes[sortedStrikes.size / 2]
        val majorStrikeShift = prev.medianStrikeScale != null &&
            abs(medianStrike - prev.medianStrikeScale) / maxOf(1.0, prev.medianStrikeScale) > 0.2
        val dateChanged = prev.tradeDateStr.isNotEmpty() && prev.tradeDateStr != tradeDateStr
        val reset = dateChanged || majorStrikeShift

        val nextCells = if (reset) mutableMapOf() else prev.cells.toMutableMap()
        val nextPending = if (reset) mutableMapOf() else prev.pendingAbnormal.toMutableMap()

        data class Candidate(
            val key: String,
            val strike: String,
            val side: OptionSide,
            val oldVol: Long,
            val newVol: Long,
            val gain: Long,
            val bounds: ScreenRect
        )

        val ceList = mutableListOf<Candidate>()
        val peList = mutableListOf<Candidate>()
        var updated = false

        fun inspect(strike: String, side: OptionSide, m: OptionChainSideMetrics, out: MutableList<Candidate>) {
            val curr = m.volume ?: return
            val bounds = m.volumeBounds ?: return
            val key = "${side.name}:$strike"
            val existing = nextCells[key]
            if (existing == null) {
                nextCells[key] = TrackedVolumeMemory(strike, side, curr, curr)
                nextPending.remove(key)
                return
            }
            val old = existing.newVolume
            if (curr == old) {
                nextPending.remove(key)
                return
            }
            val abnormalDrop = curr < old
            val abnormalJump = old >= 10_000L && curr > old * 5L
            if (abnormalDrop || abnormalJump) {
                if (nextPending[key] != curr) {
                    nextPending[key] = curr
                    return
                }
                nextPending.remove(key)
                nextCells[key] = TrackedVolumeMemory(strike, side, old, curr)
                return
            }
            nextPending.remove(key)
            val gain = curr - old
            updated = true
            nextCells[key] = TrackedVolumeMemory(strike, side, old, curr)
            out += Candidate(key, strike, side, old, curr, gain, bounds)
        }

        for (r in snapshot.rows) {
            inspect(r.strike, OptionSide.CE, r.call, ceList)
            inspect(r.strike, OptionSide.PE, r.put, peList)
        }

        if (!updated && !reset) {
            val carried = mutableListOf<VolumeGainStarBadge>()
            for (r in snapshot.rows) {
                prev.latestStars["CE:${r.strike}"]?.let { b ->
                    r.call.volumeBounds?.let { carried += b.copy(volumeBounds = it) }
                }
                prev.latestStars["PE:${r.strike}"]?.let { b ->
                    r.put.volumeBounds?.let { carried += b.copy(volumeBounds = it) }
                }
            }
            return VolumeTickResult(
                nextState = prev.copy(
                    tradeDateStr = tradeDateStr,
                    medianStrikeScale = medianStrike,
                    cells = nextCells,
                    pendingAbnormal = nextPending
                ),
                badges = carried,
                newLogs = emptyList(),
                changed = false
            )
        }

        val ceRanks = rankPositiveGains(ceList.map { it.key to it.gain })
        val peRanks = rankPositiveGains(peList.map { it.key to it.gain })
        val nextTick = if (reset) 1 else prev.tickCount + 1
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

        val badges = mutableListOf<VolumeGainStarBadge>()
        val nextLatestStars = mutableMapOf<String, VolumeGainStarBadge>()
        val newLogs = mutableListOf<VolumeGainLogEntry>()

        fun emit(items: List<Candidate>, ranks: Map<String, Int>) {
            for (c in items) {
                val stars = ranks[c.key] ?: 0
                val starStr = starsText(stars)
                val badge = VolumeGainStarBadge(
                    key = c.key,
                    strike = c.strike,
                    side = c.side,
                    oldVolume = c.oldVol,
                    newVolume = c.newVol,
                    gain = c.gain,
                    stars = stars,
                    starText = starStr,
                    volumeBounds = c.bounds
                )
                if (stars > 0) {
                    badges += badge
                    nextLatestStars[c.key] = badge
                }
                newLogs += VolumeGainLogEntry(
                    id = "vlog_${nextTick}_${c.key}",
                    tickNumber = nextTick,
                    timestamp = ts,
                    strike = c.strike,
                    side = c.side,
                    oldVolume = c.oldVol,
                    newVolume = c.newVol,
                    gain = c.gain,
                    stars = stars,
                    starText = starStr
                )
            }
        }

        emit(ceList, ceRanks)
        emit(peList, peRanks)

        val mergedLogs = (newLogs + prev.logs).take(120)
        return VolumeTickResult(
            nextState = State(
                tradeDateStr = tradeDateStr,
                medianStrikeScale = medianStrike,
                tickCount = nextTick,
                cells = nextCells,
                pendingAbnormal = nextPending,
                latestStars = nextLatestStars,
                logs = mergedLogs
            ),
            badges = badges,
            newLogs = newLogs,
            changed = true
        )
    }

    fun isNseMarketOpen(nowMs: Long = System.currentTimeMillis()): Boolean {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata")).apply {
            timeInMillis = nowMs
        }
        val day = cal.get(Calendar.DAY_OF_WEEK)
        if (day == Calendar.SATURDAY || day == Calendar.SUNDAY) return false
        val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return mins in (9 * 60 + 15)..(15 * 60 + 30)
    }

    fun evaluateStatus(
        ocrActive: Boolean,
        detected: Boolean,
        autoPausedNotVisible: Boolean = false
    ): RecognitionStatusState {
        if (autoPausedNotVisible) return RecognitionStatusState.OPTION_CHAIN_NOT_VISIBLE
        if (!ocrActive) return RecognitionStatusState.NOT_DETECTED
        if (!detected) return RecognitionStatusState.OPTION_CHAIN_NOT_VISIBLE
        return RecognitionStatusState.RECOGNITION_ON
    }
}
