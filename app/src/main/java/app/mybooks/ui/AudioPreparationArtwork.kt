package app.mybooks.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val Pond = Color(0xFF1F4E5A)
private val Deep = Color(0xFF123A42)
private val Moss = Color(0xFF7FB069)
private val Belly = Color(0xFFFFF1CF)
private val Gold = Color(0xFFF2C14E)
private val Violet = Color(0xFFB18ACC)
private val PondInk = Color(0xFF17332F)
private val Covers = listOf(Color(0xFFC97558), Color(0xFFD7A34D), Color(0xFF886580))
private fun ease(value: Float) = value.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun along(a: Offset, b: Offset, t: Float) = Offset(mix(a.x, b.x, t), mix(a.y, b.y, t))
private fun turned(point: Offset, degrees: Float): Offset {
    val angle = degrees * PI.toFloat() / 180f
    return Offset(point.x * cos(angle) - point.y * sin(angle), point.x * sin(angle) + point.y * cos(angle))
}
private fun DrawScope.line(a: Offset, b: Offset, color: Color, width: Float = 1.3f) = drawLine(color, a, b, width, StrokeCap.Round)
private fun DrawScope.trace(path: Path, color: Color = PondInk, width: Float = 1.3f) = drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round))

/** One continuous whole-body journey. Arms stay beside the body; books are hugged, never reeled in. */
internal fun DrawScope.drawPondReader(stage: BookWorkStage, progress: Float?, seconds: Float, animated: Boolean) {
    val frame = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(Offset.Zero, Size(320f, 180f)), CornerRadius(14f))) }
    clipPath(frame) {
        drawRect(Pond)
        drawOval(Deep.copy(alpha = .42f), Offset(-45f, 135f), Size(405f, 90f))
        // The moon and shell fill are exclusively workload-driven, including at reduced motion.
        clipRect(bottom = 140f) {
            val moonY = 154f - (progress ?: 0f) * 119f
            drawCircle(Belly.copy(alpha = .9f), 11f, Offset(279f, moonY))
            drawCircle(Pond, 9.5f, Offset(284f, moonY - 3f))
        }
        for (i in 0..3) {
            line(Offset(16f + i * 71f, 165f - i % 2 * 7f), Offset(45f + i * 71f, 165f - i % 2 * 7f), Belly.copy(alpha = .10f), .8f)
        }
        lilyPad(Offset(59f, 147f), 68f)
        lilyPad(Offset(162f, 155f), 91f)
        lilyPad(Offset(266f, 147f), 67f)
        val complete = progress ?: 0f
        val remaining = progress?.let { 1f - it } ?: .65f
        pondPile(Offset(42f, 143f), remaining)
        pondPile(Offset(249f, 143f), complete)
        val finished = progress == 1f
        val t = if (!animated) 3.5f else seconds
        val home = Offset(160f, 148f)
        val sourceBook = Offset(58f, 145.6f - remaining * 30f)
        val sourceAngle = mix(-70f, 10f, remaining)
        val leftHug = Offset(-15f, -18f)
        val pickup = sourceBook - turned(leftHug, sourceAngle)
        val leftStand = Offset(82f, 140f)
        val deliveryBook = Offset(265f, 145.6f - complete * 30f)
        val deliveryAngle = mix(70f, -10f, complete)
        val rightHug = Offset(15f, -18f)
        val delivery = deliveryBook - turned(rightHug, deliveryAngle)
        var frog = home
        var rotation = 0f
        var squash = 1f
        var bookOffset = Offset(0f, -19f)
        var carrying = false
        var opening = 0f
        var pat = 0f
        val holding = !finished && t in 2.4f..4.8f
        val hold = ((t - 2.4f) / 2.4f).coerceIn(0f, 1f)
        fun hop(a: Offset, b: Offset, u: Float, height: Float): Offset {
            val travel = ease(u)
            return along(a, b, travel).let { it.copy(y = it.y - sin(u.coerceIn(0f, 1f) * PI.toFloat()) * height) }
        }
        when {
            finished -> { frog = Offset(181f, 154f); rotation = -67f }
            t < .6f -> squash = 1f - .17f * ease(t / .6f)
            t < 1f -> {
                val u = (t - .6f) / .4f
                frog = hop(home, pickup, u, 28f)
                rotation = sourceAngle * ease(u)
                squash = mix(.83f, 1f, ease(u)) + sin(u * PI.toFloat()) * .08f
            }
            t < 1.6f -> {
                val u = ease((t - 1f) / .6f)
                frog = along(pickup, leftStand, u)
                rotation = mix(sourceAngle, 9f, u)
                bookOffset = leftHug
                carrying = true
                squash = 1f - sin(u * PI.toFloat()) * .07f
            }
            t < 2.4f -> {
                val u = (t - 1.6f) / .8f
                frog = if (u < .5f) hop(leftStand, Offset(122f, 146f), u * 2f, 15f)
                    else hop(Offset(122f, 146f), home, (u - .5f) * 2f, 18f)
                rotation = mix(9f, 0f, ease(u))
                squash = .96f + .04f * cos(u * PI.toFloat() * 4f)
                bookOffset = along(leftHug, Offset(0f, -19f), ease(u))
                carrying = true
            }
            t < 4.8f -> {
                carrying = true
                opening = ease((t - 2.4f) / .35f)
                if (stage == BookWorkStage.VERIFYING) rotation = sin(hold * PI.toFloat()) * 3f
                if (stage == BookWorkStage.PREPARING) squash = 1f + sin(hold * PI.toFloat()) * .055f
            }
            t < 5.2f -> { carrying = true; opening = 1f - ease((t - 4.8f) / .4f) }
            t < 6f -> {
                val u = (t - 5.2f) / .8f
                frog = hop(home, delivery, u, 23f)
                rotation = deliveryAngle * ease(u)
                bookOffset = along(Offset(0f, -19f), rightHug, ease(u))
                carrying = true
                squash = 1f - .08f * sin(u * PI.toFloat())
            }
            t < 6.6f -> {
                frog = delivery; rotation = deliveryAngle
                pat = sin((t - 6f) / .6f * PI.toFloat() * 4f).coerceAtLeast(0f)
                // At contact the carried book merges into the actual-progress pile.
            }
            else -> {
                val u = (t - 6.6f) / .6f
                frog = hop(delivery, home, u, 24f)
                rotation = deliveryAngle * (1f - ease(u))
            }
        }
        // A restrained landing ripple stays attached to the pads rather than implying completed work.
        if (animated && (t in 1f..1.3f || t in 6f..6.3f)) {
            val u = if (t < 2f) (t - 1f) / .3f else (t - 6f) / .3f
            drawOval(Gold.copy(alpha = (1f - u) * .3f), Offset(frog.x - 24f - u * 8f, 145f), Size(48f + u * 16f, 8f), style = Stroke(.9f))
        }
        val shellAtRest = Offset(207f, 136f)
        val earAmount = if (holding && stage == BookWorkStage.VERIFYING) minOf(ease(hold / .18f), ease((1f - hold) / .18f)) else 0f
        val shellPosition = along(shellAtRest, Offset(183f, 111f), earAmount)
        if (holding) drawPondStage(stage, hold, progress, animated, shellPosition)
        pondShell(shellPosition, progress ?: 0f, if (stage == BookWorkStage.CONVERTING && holding) lerp(Gold, Violet, hold) else Gold)
        if (stage == BookWorkStage.SAVING && (holding || finished)) {
            val lidY = if (finished) shellPosition.y - 13f else mix(112f, shellPosition.y - 13f, ease(hold / .45f))
            drawOval(Covers[1], Offset(shellPosition.x - 12f, lidY - 4f), Size(24f, 8f))
            trace(Path().apply { moveTo(shellPosition.x - 11, lidY); quadraticBezierTo(shellPosition.x, lidY - 12, shellPosition.x + 11, lidY) })
            line(Offset(shellPosition.x, lidY - 8), Offset(shellPosition.x + 2, lidY - 12), Covers[1], 2f)
            if (hold > .5f || finished) sparkle(Offset(shellPosition.x + 18f, shellPosition.y - 17f), Gold, if (animated) sin((hold - .5f) * PI.toFloat() * 2f).coerceAtLeast(.2f) else 1f)
        }
        translate(frog.x, frog.y) {
            rotate(rotation, Offset.Zero) {
                scale(1f + (1f - squash) * .25f, squash, Offset.Zero) {
                    pondFrog(finished || t > 7.06f, finished, stage == BookWorkStage.PREPARING && holding, hold,
                        carrying, bookOffset, opening, pat, stage == BookWorkStage.VERIFYING && holding)
                }
            }
        }
    }
    drawRoundRect(Belly.copy(alpha = .16f), Offset.Zero, Size(320f, 180f), CornerRadius(14f), style = Stroke(1f))
}

private fun DrawScope.lilyPad(center: Offset, width: Float) {
    drawOval(Deep, center + Offset(-width / 2, -1f), Size(width, 13f))
    val pad = Path().apply {
        moveTo(center.x + width * .5f, center.y)
        cubicTo(center.x + width * .45f, center.y - 12f, center.x - width * .45f, center.y - 12f, center.x - width * .5f, center.y)
        cubicTo(center.x - width * .45f, center.y + 9f, center.x + width * .28f, center.y + 10f, center.x + width * .5f, center.y)
        lineTo(center.x + 5f, center.y - 1f); close()
    }
    drawPath(pad, Color(0xFF507B62)); trace(pad, Color(0xFF88A477), .8f)
    line(center + Offset(-width * .3f, 1f), center + Offset(3f, -1f), Moss.copy(alpha = .55f), .7f)
}

private fun DrawScope.pondPile(base: Offset, fraction: Float) {
    repeat(10) { index ->
        val amount = (fraction * 10f - index).coerceIn(0f, 1f)
        if (amount > 0f) pondBook(base + Offset(if (index % 2 == 0) 0f else 1f, -index * 3f - 2.5f * amount),
            32f, 2.5f * amount, Covers[index % Covers.size])
    }
}
private fun DrawScope.pondBook(at: Offset, width: Float, height: Float, color: Color) {
    drawRoundRect(color, at, Size(width, height), CornerRadius(.8f))
    drawRoundRect(PondInk, at, Size(width, height), CornerRadius(.8f), style = Stroke(.7f))
    if (height > 4f) line(at + Offset(4f, 1f), at + Offset(4f, height - 1f), Belly.copy(alpha = .65f), .8f)
}

private fun DrawScope.pondShell(center: Offset, fill: Float, sound: Color) {
    drawOval(Violet.copy(alpha = .75f), center + Offset(-15f, -14f), Size(30f, 26f))
    drawOval(PondInk, center + Offset(-15f, -14f), Size(30f, 26f), style = Stroke(1f))
    val spiral = Path()
    repeat(65) { step ->
        val angle = step / 64f * PI.toFloat() * 4.5f
        val radius = 1f + step / 64f * 11f
        val x = center.x + cos(angle) * radius
        val y = center.y - 2f + sin(angle) * radius
        if (step == 0) spiral.moveTo(x, y) else spiral.lineTo(x, y)
    }
    trace(spiral, Belly.copy(alpha = .26f), 1.5f)
    // The measured percentage controls the illuminated spiral length.
    if (fill > 0f) {
        val filled = Path()
        val count = (64 * fill).toInt().coerceIn(1, 64)
        repeat(count + 1) { step ->
            val angle = step / 64f * PI.toFloat() * 4.5f
            val radius = 1f + step / 64f * 11f
            val x = center.x + cos(angle) * radius
            val y = center.y - 2f + sin(angle) * radius
            if (step == 0) filled.moveTo(x, y) else filled.lineTo(x, y)
        }
        trace(filled, sound, 1.8f)
    }
    line(center + Offset(11f, 9f), center + Offset(18f, 9f), Violet, 3f)
}

private fun DrawScope.drawPondStage(stage: BookWorkStage, hold: Float, progress: Float?, animated: Boolean, shell: Offset) {
    val phase = if (animated) hold else .5f
    when (stage) {
        BookWorkStage.PREPARING -> Unit // The frog's stretch and cap touch are the motif.
        BookWorkStage.DOWNLOADING -> repeat(5) { index ->
            val travel = (phase * 2f + index / 5f) % 1f
            drawCircle(Gold.copy(alpha = .9f - travel * .3f), 1.8f,
                Offset(149f + index * 5f, mix(65f, 128f, travel)))
        }
        BookWorkStage.JOINING -> repeat(5) { index ->
            val x = 180f + index * 5.5f
            drawOval(Gold.copy(alpha = .8f), Offset(x, 122f - sin(index + phase * PI.toFloat()) * 3f), Size(8f, 5f), style = Stroke(1f))
        }
        BookWorkStage.CONVERTING -> repeat(3) { index ->
            val travel = (phase * 2f + index / 3f) % 1f
            val point = along(Offset(177f, 128f), shell + Offset(-10f, -6f), travel)
            drawArc(Gold.copy(alpha = 1f - travel * .6f), -55f, 110f, false, point + Offset(-3f, -5f), Size(6f, 10f), style = Stroke(1.2f))
        }
        BookWorkStage.VERIFYING -> {
            line(shell + Offset(17f, -5f), shell + Offset(21f, -7f), Gold.copy(alpha = .6f), .8f)
            line(shell + Offset(18f, 0f), shell + Offset(23f, 0f), Gold.copy(alpha = .6f), .8f)
        }
        BookWorkStage.SAVING -> Unit // The cap descends onto the shell, followed by its single sparkle.
    }
}

/** Local origin is the feet. Broad thighs, a pear body and short hugging arms move as one mass. */
private fun DrawScope.pondFrog(blink: Boolean, reclining: Boolean, stretching: Boolean, hold: Float,
    carrying: Boolean, book: Offset, opening: Float, pat: Float, listening: Boolean) {
    drawOval(PondInk.copy(alpha = .22f), Offset(-22f, -2f), Size(44f, 6f))
    drawOval(Moss, Offset(-23f, -16f), Size(21f, 15f))
    drawOval(Moss, Offset(2f, -16f), Size(21f, 15f))
    drawOval(PondInk, Offset(-23f, -16f), Size(21f, 15f), style = Stroke(1f))
    drawOval(PondInk, Offset(2f, -16f), Size(21f, 15f), style = Stroke(1f))
    val body = Path().apply { moveTo(-12f, -39f); cubicTo(-22f, -28f, -23f, -9f, -15f, -4f)
        quadraticBezierTo(0f, 5f, 15f, -4f); cubicTo(23f, -9f, 22f, -28f, 12f, -39f); close() }
    drawPath(body, Moss); trace(body)
    drawOval(Belly, Offset(-12f, -29f), Size(24f, 27f))
    drawOval(Moss, Offset(-20f, -49f), Size(40f, 25f))
    drawOval(PondInk, Offset(-20f, -49f), Size(40f, 25f), style = Stroke(1f))
    for (x in listOf(-11f, 11f)) {
        drawCircle(Moss, 7.5f, Offset(x, -48f)); drawCircle(PondInk, 7.5f, Offset(x, -48f), style = Stroke(.9f))
        if (blink) line(Offset(x - 3.5f, -47f), Offset(x + 3.5f, -47f), PondInk, 1.2f)
        else {
            drawCircle(Gold, 4.7f, Offset(x, -47f)); drawCircle(PondInk, 2.4f, Offset(x + 1f, -46f))
            drawCircle(Belly, 1f, Offset(x + 1.8f, -48f))
        }
    }
    trace(Path().apply { moveTo(-8f, -34f); quadraticBezierTo(0f, -29f, 8f, -34f) }, PondInk, 1f)
    drawCircle(PondInk, .8f, Offset(-3f, -38f)); drawCircle(PondInk, .8f, Offset(3f, -38f))
    // Tiny leaf cap, not clothing or the former workstation character.
    val capShift = if (stretching) sin(hold * PI.toFloat()) * 2f else 0f
    val leaf = Path().apply { moveTo(-6f, -55f - capShift); quadraticBezierTo(3f, -67f - capShift, 13f, -53f - capShift)
        quadraticBezierTo(4f, -48f - capShift, -6f, -55f - capShift); close() }
    drawPath(leaf, Color(0xFFA7C17C)); trace(leaf, PondInk, .8f)
    line(Offset(-3f, -54f - capShift), Offset(9f, -54f - capShift), Moss, .7f)
    if (carrying) {
        if (opening > .02f) {
            val width = 15f + opening * 7f
            val pages = Path().apply { moveTo(book.x, book.y - 3f); quadraticBezierTo(book.x - 10f, book.y - 10f, book.x - width, book.y - 7f)
                lineTo(book.x - width, book.y + 4f); quadraticBezierTo(book.x - 10f, book.y + 2f, book.x, book.y + 8f)
                quadraticBezierTo(book.x + 10f, book.y + 2f, book.x + width, book.y + 4f); lineTo(book.x + width, book.y - 7f)
                quadraticBezierTo(book.x + 10f, book.y - 10f, book.x, book.y - 3f); close() }
            drawPath(pages, Belly); trace(pages, PondInk, .9f)
            line(book + Offset(0f, -3f), book + Offset(0f, 8f), Covers[0], 1f)
            for (row in 0..2) {
                line(book + Offset(-width + 4, -3f + row * 3f), book + Offset(-5f, row * 3f), Covers[2].copy(alpha = .6f), .7f)
                line(book + Offset(5f, row * 3f), book + Offset(width - 4, -3f + row * 3f), Covers[2].copy(alpha = .6f), .7f)
            }
        } else pondBook(book + Offset(-16f, -3f), 32f, 6f, Covers[0])
    }
    // Arms remain compact around the belly, lap book, cap or ear.
    val leftHand = when {
        stretching -> along(Offset(-13f, -18f), Offset(-9f, -50f), minOf(ease(hold / .18f), ease((.65f - hold) / .2f)))
        carrying -> Offset((book.x - 13f).coerceAtLeast(-25f), book.y + 1f)
        else -> Offset(-12f, -14f)
    }
    val rightHand = when {
        listening -> Offset(22f, -35f)
        pat > 0f -> Offset(19f, -17f - pat * 5f)
        carrying -> Offset((book.x + 13f).coerceAtMost(25f), book.y + 1f)
        stretching -> along(Offset(13f, -18f), Offset(24f, -30f), sin(hold * PI.toFloat()).coerceAtLeast(0f))
        else -> Offset(12f, -14f)
    }
    for ((shoulder, hand) in listOf(Offset(-16f, -29f) to leftHand, Offset(16f, -29f) to rightHand)) {
        val arm = Path().apply { moveTo(shoulder.x, shoulder.y); quadraticBezierTo(shoulder.x * 1.25f, hand.y, hand.x, hand.y) }
        trace(arm, PondInk, 5f); trace(arm, Moss, 3.4f); drawCircle(Moss, 2.4f, hand)
    }
}

private fun DrawScope.sparkle(center: Offset, color: Color, strength: Float) {
    val radius = 4f * strength
    line(center + Offset(-radius, 0f), center + Offset(radius, 0f), color, 1f)
    line(center + Offset(0f, -radius), center + Offset(0f, radius), color, 1f)
}
