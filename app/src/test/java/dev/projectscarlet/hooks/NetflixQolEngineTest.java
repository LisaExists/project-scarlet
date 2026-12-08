package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.projectscarlet.ScarletConfig;

import org.junit.Test;

import java.lang.reflect.Constructor;
import java.util.List;

/**
 * Pure-JVM JUnit 4 unit tests for {@link NetflixQolEngine} (Phases 1–3 QoL policies).
 */
public final class NetflixQolEngineTest {

    @Test
    public void defaultEmptyConfigDisablesEveryPhase1To3Feature() {
        NetflixQolEngine.Config empty = NetflixQolEngine.Config.EMPTY;
        assertFalse(empty.anyEnabled());
        assertFalse(empty.anyPlayerAutomationEnabled());
        assertFalse(empty.isCustomLaunchTabEnabled());
        assertEquals(0, empty.activeFeatureCount());
        assertEquals(ScarletConfig.POST_PLAY_DEFAULT, empty.postPlayMode);
        assertEquals(ScarletConfig.LAUNCH_TAB_DEFAULT, empty.defaultLaunchTab);
        assertEquals(1.0f, empty.subtitleScale, 0.0001f);
        assertEquals(0, empty.subtitleBottomOffsetDp);
    }

    @Test
    public void playerActionClassifierHandlesLocalizedLabelsAndResourceIds() {
        assertEquals(
                NetflixQolEngine.PlayerActionKind.SKIP_INTRO,
                NetflixQolEngine.classifyPlayerActionView("Skip Intro", "", "")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.SKIP_INTRO,
                NetflixQolEngine.classifyPlayerActionView("Intro überspringen", "", "")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.SKIP_INTRO,
                NetflixQolEngine.classifyPlayerActionView("", "", "skip_intro_button")
        );

        assertEquals(
                NetflixQolEngine.PlayerActionKind.SKIP_RECAP,
                NetflixQolEngine.classifyPlayerActionView("Skip Recap", "", "")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.SKIP_RECAP,
                NetflixQolEngine.classifyPlayerActionView("", "Rückblick überspringen", "")
        );

        assertEquals(
                NetflixQolEngine.PlayerActionKind.CONTINUE_WATCHING,
                NetflixQolEngine.classifyPlayerActionView("Continue Watching", "", "")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.CONTINUE_WATCHING,
                NetflixQolEngine.classifyPlayerActionView("Play Without Asking", "", "")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.CONTINUE_WATCHING,
                NetflixQolEngine.classifyPlayerActionView("", "", "interrupter_continue_btn")
        );

        assertEquals(
                NetflixQolEngine.PlayerActionKind.NEXT_EPISODE,
                NetflixQolEngine.classifyPlayerActionView("Next Episode", "", "")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.NEXT_EPISODE,
                NetflixQolEngine.classifyPlayerActionView("", "", "postplay_next_button")
        );

        assertEquals(
                NetflixQolEngine.PlayerActionKind.WATCH_CREDITS,
                NetflixQolEngine.classifyPlayerActionView("Watch Credits", "", "")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.WATCH_CREDITS,
                NetflixQolEngine.classifyPlayerActionView("Abspann ansehen", "", "")
        );

        // Unrelated buttons must never match
        assertNull(NetflixQolEngine.classifyPlayerActionView("Play", "", "play_button"));
        assertNull(NetflixQolEngine.classifyPlayerActionView("Audio & Subtitles", "", "btn_subs"));
        assertNull(NetflixQolEngine.classifyPlayerActionView("Episodes", "", "episodes_button"));
        assertNull(NetflixQolEngine.classifyPlayerActionView(null, null, null));
    }

    @Test
    public void postPlayModeTriggersOnlySelectedAction() {
        NetflixQolEngine.Config autoNext = new NetflixQolEngine.Config(
                true, false, false, ScarletConfig.POST_PLAY_AUTO_NEXT,
                false, false, false, 1.0f, 0, false, false, ScarletConfig.LAUNCH_TAB_DEFAULT
        );
        assertTrue(NetflixQolEngine.shouldTriggerPlayerAction(
                NetflixQolEngine.PlayerActionKind.SKIP_INTRO, autoNext));
        assertFalse(NetflixQolEngine.shouldTriggerPlayerAction(
                NetflixQolEngine.PlayerActionKind.SKIP_RECAP, autoNext));
        assertTrue(NetflixQolEngine.shouldTriggerPlayerAction(
                NetflixQolEngine.PlayerActionKind.NEXT_EPISODE, autoNext));
        assertFalse(NetflixQolEngine.shouldTriggerPlayerAction(
                NetflixQolEngine.PlayerActionKind.WATCH_CREDITS, autoNext));

        NetflixQolEngine.Config watchCredits = new NetflixQolEngine.Config(
                false, false, false, ScarletConfig.POST_PLAY_WATCH_CREDITS,
                false, false, false, 1.0f, 0, false, false, ScarletConfig.LAUNCH_TAB_DEFAULT
        );
        assertFalse(NetflixQolEngine.shouldTriggerPlayerAction(
                NetflixQolEngine.PlayerActionKind.NEXT_EPISODE, watchCredits));
        assertTrue(NetflixQolEngine.shouldTriggerPlayerAction(
                NetflixQolEngine.PlayerActionKind.WATCH_CREDITS, watchCredits));
    }

    @Test
    public void contentAdvisoryAndSubtitleContainerGuardsProtectPlayerControls() {
        assertTrue(NetflixQolEngine.isContentAdvisoryView("content_advisory_view", "FrameLayout"));
        assertTrue(NetflixQolEngine.isContentAdvisoryView("", "ContentAdvisoryView"));
        assertFalse(NetflixQolEngine.isContentAdvisoryView("subtitle_advisory", "SubtitleView"));
        assertFalse(NetflixQolEngine.isContentAdvisoryView("player_root", "ConstraintLayout"));

        assertTrue(NetflixQolEngine.isSubtitleContainerView("subtitle_container", "FrameLayout"));
        assertTrue(NetflixQolEngine.isSubtitleContainerView("", "NetflixSubtitleView"));
        assertFalse(NetflixQolEngine.isSubtitleContainerView("subtitle_picker_button", "Button"));
        assertFalse(NetflixQolEngine.isSubtitleContainerView("subtitle_settings_menu", "View"));
    }

    @Test
    public void browsePreviewSuppressionNeverEngagesDuringFullscreenPlaybackOrPip() {
        NetflixQolEngine.Config previewsOff = new NetflixQolEngine.Config(
                false, false, false, ScarletConfig.POST_PLAY_DEFAULT,
                false, false, false, 1.0f, 0, false, true, ScarletConfig.LAUNCH_TAB_DEFAULT
        );
        // Active browse activity (Home/Details) -> suppress
        assertTrue(NetflixQolEngine.shouldSuppressBrowsePreview(previewsOff, true, false, false));
        // Fullscreen video player -> NEVER suppress
        assertFalse(NetflixQolEngine.shouldSuppressBrowsePreview(previewsOff, true, true, false));
        // Picture-in-Picture -> NEVER suppress
        assertFalse(NetflixQolEngine.shouldSuppressBrowsePreview(previewsOff, true, false, true));
        // No resumed activity (background) -> NEVER suppress
        assertFalse(NetflixQolEngine.shouldSuppressBrowsePreview(previewsOff, false, false, false));
        // Feature disabled -> NEVER suppress
        assertFalse(NetflixQolEngine.shouldSuppressBrowsePreview(
                NetflixQolEngine.Config.EMPTY, true, false, false));
    }

    @Test
    public void launchTabMatcherAndNumericClampingEnforceSafeBounds() {
        assertTrue(NetflixQolEngine.matchesLaunchTabTarget(
                ScarletConfig.LAUNCH_TAB_SEARCH, "Search", "", ""));
        assertTrue(NetflixQolEngine.matchesLaunchTabTarget(
                ScarletConfig.LAUNCH_TAB_MY_NETFLIX, "", "My Netflix", ""));
        assertFalse(NetflixQolEngine.matchesLaunchTabTarget(
                ScarletConfig.LAUNCH_TAB_SEARCH, "Home", "Home", "tab_home"));
        assertFalse(NetflixQolEngine.matchesLaunchTabTarget(
                ScarletConfig.LAUNCH_TAB_DEFAULT, "Search", "Search", "tab_search"));

        assertEquals(0.75f, NetflixQolEngine.clampSubtitleScale(0.2f), 0.0001f);
        assertEquals(1.75f, NetflixQolEngine.clampSubtitleScale(4.0f), 0.0001f);
        assertEquals(1.0f, NetflixQolEngine.clampSubtitleScale(Float.NaN), 0.0001f);
        assertEquals(0, NetflixQolEngine.clampSubtitleOffsetDp(-12));
        assertEquals(96, NetflixQolEngine.clampSubtitleOffsetDp(240));
        assertTrue(NetflixQolEngine.isValidSavedBrightness(0.55f));
        assertFalse(NetflixQolEngine.isValidSavedBrightness(-1.0f));
        assertFalse(NetflixQolEngine.isValidSavedBrightness(0.0f));
        assertFalse(NetflixQolEngine.isValidSavedBrightness(1.5f));
    }

    @Test
    public void nativeSkipCreditsTypeAndHidePlayerThumbsPoliciesWork() {
        assertEquals(
                NetflixQolEngine.PlayerActionKind.SKIP_INTRO,
                NetflixQolEngine.classifySkipCreditsType("Intro")
        );
        assertEquals(
                NetflixQolEngine.PlayerActionKind.SKIP_RECAP,
                NetflixQolEngine.classifySkipCreditsType("Recap")
        );
        assertNull(NetflixQolEngine.classifySkipCreditsType("Content(label=Promo, end=10)"));
        assertNull(NetflixQolEngine.classifySkipCreditsType(null));

        assertFalse(NetflixQolEngine.Config.EMPTY.hidePlayerThumbs);
        NetflixQolEngine.Config thumbsHidden = new NetflixQolEngine.Config(
                false, false, false, ScarletConfig.POST_PLAY_DEFAULT,
                false, false, true, false, 1.0f, 0, false, false, ScarletConfig.LAUNCH_TAB_DEFAULT
        );
        assertTrue(thumbsHidden.hidePlayerThumbs);
        assertTrue(thumbsHidden.anyEnabled());
        assertEquals(1, thumbsHidden.activeFeatureCount());
    }

    private interface FakeThumbsApi {}

    private static final class FakeThumbsInput implements FakeThumbsApi {}

    private interface FakeEventSink {
        Object invoke(Object event);
    }

    private static final class DefaultConstructorMarker {}

    @SuppressWarnings("unused")
    private static final class FakeTopBarState {
        public FakeTopBarState(boolean visible, FakeThumbsInput thumbs) {}

        public FakeTopBarState(
                boolean visible,
                FakeThumbsInput thumbs,
                int defaultMask,
                DefaultConstructorMarker marker
        ) {}
    }

    @SuppressWarnings("unused")
    private static final class FakePlayerUiState {
        public FakePlayerUiState(
                FakeTopBarState topBar,
                String a,
                String b,
                String c,
                String d,
                String e,
                String f,
                String g,
                String h,
                FakeEventSink eventSink
        ) {}

        public FakePlayerUiState(
                FakeTopBarState topBar,
                String a,
                String b,
                String c,
                String d,
                String e,
                String f,
                String g,
                String h,
                FakeEventSink eventSink,
                int defaultMask,
                DefaultConstructorMarker marker
        ) {}
    }

    @Test
    public void reflectionHelpersSkipDefaultConstructorMarkerAndResolveSinkAndThumbsParams() {
        List<Constructor<?>> topBarCtors =
                NetflixQolEngine.selectPrimaryConstructors(FakeTopBarState.class);
        assertEquals(1, topBarCtors.size());
        assertEquals(2, topBarCtors.get(0).getParameterCount());
        assertFalse(NetflixQolEngine.isKotlinDefaultSyntheticConstructor(topBarCtors.get(0)));

        for (Constructor<?> ctor : FakeTopBarState.class.getDeclaredConstructors()) {
            if (ctor.getParameterCount() == 4) {
                assertTrue(NetflixQolEngine.isKotlinDefaultSyntheticConstructor(ctor));
            }
        }

        // Exact type match and interface/supertype fallback
        assertEquals(1, NetflixQolEngine.findParamIndexByType(
                topBarCtors.get(0).getParameterTypes(), FakeThumbsInput.class));
        assertEquals(1, NetflixQolEngine.findParamIndexByType(
                new Class<?>[]{boolean.class, FakeThumbsApi.class}, FakeThumbsInput.class));
        assertEquals(-1, NetflixQolEngine.findParamIndexByType(
                new Class<?>[]{boolean.class, Object.class}, FakeThumbsInput.class));

        // PlayerUiState skips synthetic DefaultConstructorMarker overload and resolves eventSink
        List<Constructor<?>> uiCtors =
                NetflixQolEngine.selectPrimaryConstructors(FakePlayerUiState.class);
        assertEquals(1, uiCtors.size());
        assertEquals(10, uiCtors.get(0).getParameterCount());
        assertEquals(9, NetflixQolEngine.resolveEventSinkParamIndex(
                uiCtors.get(0).getParameterTypes()));

        // Even if given the 12-arg synthetic signature directly, sink index must still be 9 (not 11!)
        for (Constructor<?> ctor : FakePlayerUiState.class.getDeclaredConstructors()) {
            if (ctor.getParameterCount() == 12) {
                assertEquals(9, NetflixQolEngine.resolveEventSinkParamIndex(
                        ctor.getParameterTypes()));
            }
        }
    }
}
