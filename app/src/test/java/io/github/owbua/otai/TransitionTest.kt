package io.github.owbua.otai

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.owbua.otai.ui.NavMotion
import io.github.owbua.otai.ui.OverviewRoute
import io.github.owbua.otai.ui.RecipeRoute
import io.github.owbua.otai.ui.components.LocalNavAnimatedScope
import io.github.owbua.otai.ui.components.LocalSharedTransitionScope
import io.github.owbua.otai.ui.components.ArtCover
import io.github.owbua.otai.ui.components.LocalArtCover
import androidx.compose.runtime.remember
import io.github.owbua.otai.ui.overview.FILTER_ALL
import io.github.owbua.otai.ui.overview.OverviewActions
import io.github.owbua.otai.ui.overview.OverviewContent
import io.github.owbua.otai.ui.overview.buildOverview
import io.github.owbua.otai.ui.recipe.RecipeActions
import io.github.owbua.otai.ui.recipe.RecipeContent
import io.github.owbua.otai.ui.theme.OtaiTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Übergang Übersicht ↔ Rezept mit der Kachel als gemeinsamem Element. Hält die Zeit an und
 * speichert Einzelbilder nach build/transition-frames/ zur Sichtprüfung.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class TransitionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @org.junit.Before fun decodeOnMainThread() {
        io.github.owbua.otai.ui.components.PhotoLoading.dispatcher = kotlinx.coroutines.Dispatchers.Main
    }

    /**
     * @param copies so oft stehen die Rezepte in der Übersicht (mit eigener ID), damit sie scrollen kann
     * @param scrolled Übersicht vor dem Öffnen ein Stück hochwischen (Kopf klappt dabei ein)
     * @param column geöffnet wird eine sichtbare Kachel dieser Spalte (0 = links, 1 = rechts)
     * @param underHeader nach dem Scrollen ein Stück zurückwischen, bis der Kopf wieder ganz da ist, und
     *   eine Kachel öffnen, deren oberer Teil unter dem Kopf liegt
     */
    private fun run(
        withPhotos: Boolean, prefix: String, gesture: Boolean = false,
        copies: Int = 1, scrolled: Boolean = false, column: Int = 0, underHeader: Boolean = false,
    ) {
        val photos = TestData.zipWithPhotos
        val base = if (withPhotos) photos.values.map { it.first } else listOf(TestData.bauerntopf, TestData.hackPilz)
        val recipes = (1..copies).flatMap { n -> base.map { if (n == 1) it else it.copy(id = "${it.id}-$n", title = "${it.title} $n") } }
        val overview = buildOverview(recipes, "", FILTER_ALL)
        val photoFor: (String?) -> java.io.File? = { name -> if (!withPhotos || name == null) null else photos.values.firstOrNull { it.first.photo == name }?.second }
        lateinit var nav: NavHostController
        compose.setContent {
            OtaiTheme {
                nav = rememberNavController()
                SharedTransitionLayout {
                    CompositionLocalProvider(LocalSharedTransitionScope provides this, LocalArtCover provides remember { ArtCover() }) {
                        NavHost(
                            nav, startDestination = OverviewRoute,
                            enterTransition = NavMotion.enter, exitTransition = NavMotion.exit,
                            popEnterTransition = NavMotion.popEnter, popExitTransition = NavMotion.popExit,
                            predictivePopEnterTransition = NavMotion.predictivePopEnter, predictivePopExitTransition = NavMotion.predictivePopExit,
                        ) {
                            composable<OverviewRoute> {
                                CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                                    OverviewContent(
                                        state = overview,
                                        photoFile = photoFor,
                                        actions = OverviewActions(onOpen = { nav.navigate(RecipeRoute(it)) }),
                                    )
                                }
                            }
                            composable<RecipeRoute> { entry ->
                                val r = recipes.first { it.id == entry.toRoute<RecipeRoute>().id }
                                CompositionLocalProvider(LocalNavAnimatedScope provides this) {
                                    RecipeContent(r, photoFor(r.photo), r.servings, emptySet(), RecipeActions())
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        if (scrolled) {
            compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = bottom * 0.45f) }
            compose.waitForIdle()
        }
        val count = "${overview.cards.size} Rezepte"
        if (underHeader) {
            // langsam zurückwischen: Der Kopf kommt („quick return“) und rastet ausgeklappt ein
            compose.onRoot().performTouchInput { swipeDown(startY = bottom * 0.4f, endY = bottom * 0.6f, durationMillis = 800) }
            compose.waitForIdle()
        }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val headerBottom = compose.onNodeWithText(count).fetchSemanticsNode().boundsInRoot.bottom
        val card = overview.cards.first { c ->
            val b = metaBounds(c.meta, c.title) ?: return@first false
            val left = b.left < root.width / 2
            val inColumn = if (column == 0) left else !left
            if (underHeader) {
                // oberer Teil verdeckt, Mitte (dort tippt der Test) frei
                inColumn && b.top < headerBottom && b.center.y > headerBottom + 40f
            } else {
                // vollständig sichtbar, unterhalb des Kopfs
                inColumn && b.top > root.height * 0.2f && b.bottom < root.height * 0.9f
            }
        }
        // Lage der Kachel vor dem Öffnen: Daran muss die Übersicht beim Zurückkehren vom ersten Frame an stehen
        val cardBefore = metaBounds(card.meta, card.title)!!
        // Kopf (ein- oder ausgeklappt), erkennbar an der Rezeptanzahl darin
        val headerBefore = compose.onNodeWithText(count).fetchSemanticsNode().boundsInRoot
        val stays = { assertOverviewStays(card.meta, card.title, cardBefore, count, headerBefore) }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(card.title).performClick()
        frames("$prefix-oeffnen")
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("Kochen starten").assertExists()

        compose.mainClock.autoAdvance = false
        if (gesture) {
            // Vorhersage-Zurück-Geste vom linken Rand: Zwischenstände festhalten, dann loslassen
            val back = compose.activity.onBackPressedDispatcher
            compose.runOnUiThread { back.dispatchOnBackStarted(BackEventCompat(0f, 1200f, 0f, BackEventCompat.EDGE_LEFT)) }
            for (p in listOf(0.25f, 0.5f, 0.75f)) {
                compose.runOnUiThread { back.dispatchOnBackProgressed(BackEventCompat(p * 600f, 1200f, p, BackEventCompat.EDGE_LEFT)) }
                compose.mainClock.advanceTimeBy(32)
                compose.onRoot().captureRoboImage("build/transition-frames/$prefix-geste-${(p * 100).toInt()}.png")
                stays()
            }
            compose.runOnUiThread { back.onBackPressed() }
            frames("$prefix-geste-los", stays)
        } else {
            compose.runOnUiThread { nav.popBackStack() }
            frames("$prefix-schliessen", stays)
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("Kochen starten").assertDoesNotExist()
    }

    private fun frames(name: String, check: () -> Unit = {}) {
        var t = 0L
        for (at in listOf(16L, 32L, 48L, 64L, 80L, 160L, 240L, 340L, 600L)) {
            compose.mainClock.advanceTimeBy(at - t)
            t = at
            compose.onRoot().captureRoboImage("build/transition-frames/$name-${"%03d".format(at)}.png")
            check()
        }
    }

    /**
     * Lage der Kachel im Raster: der Knoten mit Titel und Unterzeile („1 Std · Eintopf“). Die Rezeptansicht
     * hat keinen solchen Knoten. Null, solange die Übersicht nicht komponiert ist.
     */
    private fun metaBounds(meta: String, title: String) =
        compose.onAllNodes(hasText(title) and hasText(meta)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot

    /**
     * Die Kachel ist das Ziel des fliegenden Bilds. Rückt sie während des Schließens im Raster (z. B. weil
     * der Kopfabstand erst einen Frame später stimmt), springt das Bild mit. Auch der Kopf muss so stehen
     * wie beim Verlassen, sonst klappt er über die Kachelreihe, in die das Bild fliegt.
     */
    private fun assertOverviewStays(meta: String, title: String, before: Rect, count: String, headerBefore: Rect) {
        val now = metaBounds(meta, title) ?: return
        assertEquals("Kachel „$title“ verrutscht beim Zurückkehren (oben)", before.top, now.top, 1f)
        assertEquals("Kachel „$title“ verrutscht beim Zurückkehren (links)", before.left, now.left, 1f)
        val header = compose.onAllNodesWithText(count).fetchSemanticsNodes().firstOrNull()?.boundsInRoot ?: return
        assertEquals("Kopf der Übersicht steht beim Zurückkehren anders", headerBefore.top, header.top, 1f)
    }

    @Test fun recipeTransitionWithPhoto() = run(withPhotos = true, prefix = "foto")
    @Test fun recipeTransitionWithoutPhoto() = run(withPhotos = false, prefix = "ohne")
    @Test fun recipePredictiveBack() = run(withPhotos = true, prefix = "foto", gesture = true)
    @Test fun recipeTransitionRightColumnScrolled() = run(withPhotos = true, prefix = "rechts-gescrollt", copies = 6, scrolled = true, column = 1)
    @Test fun recipeTransitionLeftColumnScrolled() = run(withPhotos = true, prefix = "links-gescrollt", copies = 6, scrolled = true, column = 0)
    @Test fun recipePredictiveBackScrolled() = run(withPhotos = true, prefix = "rechts-gescrollt", gesture = true, copies = 6, scrolled = true, column = 1)
    @Test fun recipeTransitionUnderHeader() = run(withPhotos = true, prefix = "unter-kopf", copies = 6, scrolled = true, column = 1, underHeader = true)
    @Test fun recipeTransitionWithoutPhotoUnderHeader() = run(withPhotos = false, prefix = "ohne-unter-kopf", copies = 6, scrolled = true, column = 1, underHeader = true)
    @Test fun recipeTransitionWithoutPhotoRightColumn() = run(withPhotos = false, prefix = "ohne-rechts", column = 1)
}
