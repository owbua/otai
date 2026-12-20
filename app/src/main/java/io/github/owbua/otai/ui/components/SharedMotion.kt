package io.github.owbua.otai.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import kotlin.math.abs

/**
 * Gemeinsame Elemente zwischen Übersicht und Rezeptansicht: Die Kachel eines Rezepts fliegt beim
 * Öffnen in das Titelbild und beim Schließen (auch während der Zurück-Geste) an ihren Platz im Raster
 * zurück. Ohne Scope (Vorschau, Screenshot-Tests) sind die Modifier wirkungslos.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

/** Der AnimatedContent-Scope des aktuellen Navigationsziels. */
val LocalNavAnimatedScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

object KMotion {
    /** M3 „emphasized decelerate“: für hereinkommende Inhalte */
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** M3 „emphasized accelerate“: für Inhalte, die gehen */
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /**
     * Straffe Feder mit einem Hauch Nachschwingen: Die Kachel landet zusammen mit der Überblendung
     * der Screens, statt hinterherzukriechen.
     */
    @OptIn(ExperimentalSharedTransitionApi::class)
    val ArtBounds = BoundsTransform { _, _ ->
        spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = Rect.VisibilityThreshold)
    }
}

fun recipeArtKey(id: String) = "recipe-art-$id"

/**
 * Rezeptkachel bzw. Titelbild als gemeinsames Element.
 * Mit Foto ist der Inhalt auf beiden Seiten gleich → `sharedElement` (nur das Ziel wird gezeichnet,
 * kein Durchscheinen). Ohne Foto unterscheiden sich Kachel und Titelbild → `sharedBounds` blendet über.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedRecipeArt(id: String, hasPhoto: Boolean, tile: Boolean = false): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val scope = LocalNavAnimatedScope.current ?: return this
    val cover = LocalArtCover.current
    val clip = remember(cover, id) { UnderCoverClip(cover, id, letter = false) }
    val base = if (cover != null) this.reportArtRect(shared, cover, id, letter = false, tile = tile) else this
    return with(shared) {
        val state = rememberSharedContentState(recipeArtKey(id))
        if (hasPhoto) {
            base.sharedElement(
                state, scope, boundsTransform = KMotion.ArtBounds,
                clipInOverlayDuringTransition = clip,
            )
        } else {
            // Kachel und Titelbild haben dieselbe Grundfarbe; nur die Formen darauf blenden über.
            // Die alte Seite bleibt deckend stehen (ExitTransition.None), die neue blendet darüber ein → kein Durchscheinen.
            base.sharedBounds(
                state, scope,
                enter = fadeIn(tween(220, easing = KMotion.EmphasizedDecelerate)),
                exit = ExitTransition.None,
                boundsTransform = KMotion.ArtBounds,
                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                clipInOverlayDuringTransition = clip,
            )
        }
    }
}

/**
 * Die Initiale fliegt als eigenes Element mit und wird dabei skaliert statt neu gesetzt – so wächst
 * das „B“ der Kachel ins „B“ des Titelbilds, statt doppelt zu erscheinen.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedRecipeLetter(id: String, tile: Boolean): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val scope = LocalNavAnimatedScope.current ?: return this
    val cover = LocalArtCover.current
    val clip = remember(cover, id) { UnderCoverClip(cover, id, letter = true) }
    val base = if (cover != null) this.reportArtRect(shared, cover, id, letter = true, tile = tile) else this
    return with(shared) {
        base.sharedBounds(
            rememberSharedContentState("recipe-letter-$id"), scope,
            enter = fadeIn(tween(220, easing = KMotion.EmphasizedDecelerate)),
            exit = ExitTransition.None,
            boundsTransform = KMotion.ArtBounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Fit, Alignment.Center),
            zIndexInOverlay = 1f,
            clipInOverlayDuringTransition = clip,
        )
    }
}

/**
 * Knöpfe auf dem Titelbild: über dem fliegenden Bild zeichnen (sonst verschwänden sie darunter) und
 * erst einblenden, wenn es fast gelandet ist; beim Schließen sofort ausblenden.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.heroControls(): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val scope = LocalNavAnimatedScope.current ?: return this
    return with(shared) {
        with(scope) {
            this@heroControls
                .renderInSharedTransitionScopeOverlay(zIndexInOverlay = 2f)
                .animateEnterExit(
                    enter = fadeIn(tween(180, delayMillis = 220, easing = KMotion.EmphasizedDecelerate)),
                    exit = fadeOut(tween(80, easing = KMotion.EmphasizedAccelerate)),
                )
        }
    }
}

// --- Fliegendes Bild unter dem Kopf der Übersicht ---------------------------------------------------

/**
 * Was in der Übersicht über dem Raster liegt (Kopf, Statusleiste) und wo Kachel und Titelbild jedes
 * Rezepts liegen – alles in Koordinaten des SharedTransitionLayout.
 *
 * Das fliegende Bild wird in einer Ebene über allen Screens gezeichnet. Liegt die Kachel teilweise unter
 * dem Kopf, flöge es über den Kopf und rutschte erst nach dem Landen schlagartig darunter (bzw. spränge
 * beim Öffnen anfangs darüber). [UnderCoverClip] schneidet es deshalb oben zu – genau um den Teil, den der
 * Kopf am Ende von der Kachel verdeckt, und zwar anteilig zum Flugfortschritt: zu Beginn gar nicht, beim
 * Landen vollständig. So gleitet das Bild stetig unter den Kopf.
 */
@Stable
class ArtCover {
    private val covers = mutableStateMapOf<Any, Float>()
    internal val rects = mutableStateMapOf<ArtRectKey, Rect>()

    /** Unterkante des Bereichs, der über dem Raster liegt; 0, solange die Übersicht nicht da ist */
    val bottom: Float get() = covers.values.maxOrNull() ?: 0f

    internal fun setCover(owner: Any, bottom: Float) { if (covers[owner] != bottom) covers[owner] = bottom }
    internal fun removeCover(owner: Any) { covers.remove(owner) }
}

internal data class ArtRectKey(val id: String, val letter: Boolean, val tile: Boolean)

/** Wird mit dem SharedTransitionLayout bereitgestellt; ohne (Vorschau, Screenshot-Tests) kein Zuschnitt. */
val LocalArtCover = compositionLocalOf<ArtCover?> { null }

/**
 * Für Elemente der Übersicht, die über dem Raster liegen (Kopf, Statusleiste): meldet ihre Unterkante,
 * so wie sie gerade platziert sind (eingeklappter Kopf also weiter oben).
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.coversRecipeArt(): Modifier {
    val shared = LocalSharedTransitionScope.current ?: return this
    val cover = LocalArtCover.current ?: return this
    val owner = remember { Any() }
    DisposableEffect(cover) { onDispose { cover.removeCover(owner) } }
    return with(shared) {
        this@coversRecipeArt.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                coordinates?.let { cover.setCover(owner, lookaheadScopeCoordinates.localBoundingBoxOf(it, clipBounds = false).bottom) }
                placeable.place(0, 0)
            }
        }
    }
}

/** Meldet, wo Kachel bzw. Titelbild (oder ihre Initiale) im Layout liegen – nicht, wo sie gerade fliegen. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.reportArtRect(shared: SharedTransitionScope, cover: ArtCover, id: String, letter: Boolean, tile: Boolean): Modifier {
    val key = ArtRectKey(id, letter, tile)
    DisposableEffect(cover, key) { onDispose { cover.rects.remove(key) } }
    return with(shared) {
        this@reportArtRect.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                coordinates?.let {
                    val r = lookaheadScopeCoordinates.localBoundingBoxOf(it, clipBounds = false)
                    if (cover.rects[key] != r) cover.rects[key] = r
                }
                placeable.place(0, 0)
            }
        }
    }
}

/**
 * Schneidet das fliegende Bild (bzw. seine Initiale) oben zu, siehe [ArtCover]. Der Flugfortschritt ergibt
 * sich aus den aktuellen Grenzen zwischen Titelbild und Kachel; Bild und Initiale fliegen mit derselben Feder,
 * daher gilt derselbe Fortschritt für die Lage des Bilds, auf die sich der Schnitt bezieht.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
private class UnderCoverClip(private val cover: ArtCover?, private val id: String, private val letter: Boolean) :
    SharedTransitionScope.OverlayClip {
    private val path = Path()

    override fun getClipPath(
        sharedContentState: SharedTransitionScope.SharedContentState,
        bounds: Rect,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Path? {
        // sonst wie die Vorgabe (ParentClip): den Zuschnitt eines umgebenden gemeinsamen Elements übernehmen
        val parent = sharedContentState.parentSharedContentState?.clipPathInOverlay
        val cover = cover ?: return parent
        val coverBottom = cover.bottom
        val tileArt = cover.rects[ArtRectKey(id, letter = false, tile = true)] ?: return parent
        val heroArt = cover.rects[ArtRectKey(id, letter = false, tile = false)] ?: return parent
        // Teil der Kachel, den der Kopf am Ende verdeckt
        val hidden = coverBottom - tileArt.top
        if (hidden <= 0f) return parent
        val tileOwn = cover.rects[ArtRectKey(id, letter, tile = true)] ?: return parent
        val heroOwn = cover.rects[ArtRectKey(id, letter, tile = false)] ?: return parent
        val p = progress(heroOwn, tileOwn, bounds)
        // Zugeschnitten wird nur auf dem letzten Stück vor der Kachel: Beim Öffnen ist der Kopf schnell
        // ausgeblendet, beim Schließen erst nach und nach eingeblendet – dazwischen gäbe es nichts, worunter
        // das Bild verschwinden könnte.
        val cut = ((p - CUT_FROM) / (1f - CUT_FROM)).coerceIn(0f, 1f)
        if (cut <= 0f) return parent
        // Lage des Bilds bei diesem Fortschritt und die Schnittkante darin
        val artTop = lerp(heroArt.top, tileArt.top, p)
        val artHeight = lerp(heroArt.height, tileArt.height, p)
        val edge = artTop + cut * hidden * (artHeight / tileArt.height)
        path.rewind()
        path.addRect(Rect(-BIG, edge, BIG, BIG))
        return path
    }

    /** 0 = am Titelbild, 1 = an der Kachel; gemessen an der Größe, die sich am stärksten ändert */
    private fun progress(from: Rect, to: Rect, now: Rect): Float {
        val deltas = listOf(
            Triple(from.left, to.left, now.left), Triple(from.top, to.top, now.top),
            Triple(from.width, to.width, now.width), Triple(from.height, to.height, now.height),
        )
        val (a, b, x) = deltas.maxBy { abs(it.second - it.first) }
        if (abs(b - a) < 1f) return 1f
        return ((x - a) / (b - a)).coerceIn(0f, 1f)
    }

    private companion object {
        const val BIG = 1e6f
        /** Flugfortschritt, ab dem das Bild unter den Kopf gleitet */
        const val CUT_FROM = 0.4f
    }
}
