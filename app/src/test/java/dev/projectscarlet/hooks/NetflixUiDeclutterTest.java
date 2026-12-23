package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM JUnit 4 unit tests for {@link NetflixUiDeclutter} policy helpers.
 *
 * <p>Intentionally calls {@code NetflixUiDeclutter}'s {@code public static} helpers directly
 * without reflecting on its methods so tests run cleanly with {@code libxposed} excluded
 * from the runtime classpath.
 */
public final class NetflixUiDeclutterTest {

    private static final NetflixUiDeclutter.Config ALL_ENABLED =
            new NetflixUiDeclutter.Config(true, true, true, true, true, true);
    private static final NetflixUiDeclutter.Config GAMES_ONLY =
            new NetflixUiDeclutter.Config(true, false, false, false, false, false);
    private static final NetflixUiDeclutter.Config CLIPS_ONLY =
            new NetflixUiDeclutter.Config(false, true, false, false, false, false);
    private static final NetflixUiDeclutter.Config BILLBOARD_ONLY =
            new NetflixUiDeclutter.Config(false, false, true, false, false, false);
    private static final NetflixUiDeclutter.Config NEW_AND_HOT_ONLY =
            new NetflixUiDeclutter.Config(false, false, false, true, false, false);
    private static final NetflixUiDeclutter.Config PROMO_ONLY =
            new NetflixUiDeclutter.Config(false, false, false, false, true, false);
    private static final NetflixUiDeclutter.Config TOP_TEN_ONLY =
            new NetflixUiDeclutter.Config(false, false, false, false, false, true);

    @Test
    public void configEmptyPartialAndFullCountsAndEquality() {
        assertFalse(NetflixUiDeclutter.Config.EMPTY.anyEnabled());
        assertEquals(0, NetflixUiDeclutter.Config.EMPTY.enabledCount());
        assertEquals(
                NetflixUiDeclutter.Config.EMPTY,
                new NetflixUiDeclutter.Config(false, false, false, false, false, false)
        );
        assertEquals(
                NetflixUiDeclutter.Config.EMPTY.hashCode(),
                new NetflixUiDeclutter.Config(false, false, false, false, false, false).hashCode()
        );

        NetflixUiDeclutter.Config partial =
                new NetflixUiDeclutter.Config(true, false, true, false, true, false);
        assertTrue(partial.anyEnabled());
        assertEquals(3, partial.enabledCount());
        assertNotEquals(NetflixUiDeclutter.Config.EMPTY, partial);
        assertTrue(partial.toString().contains("hideGames=true"));
        assertTrue(partial.toString().contains("hideBillboard=true"));
        assertTrue(partial.toString().contains("hidePromoRows=true"));

        assertTrue(ALL_ENABLED.anyEnabled());
        assertEquals(6, ALL_ENABLED.enabledCount());
    }

    @Test
    public void emptyOrNullConfigNeverHidesAnything() {
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotBillboardSectionTreatment",
                "popularGames",
                List.of("PinotUIEntity:AppIconEntityTreatment"),
                NetflixUiDeclutter.Config.EMPTY
        ));
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotBillboardSectionTreatment",
                "popularGames",
                List.of("PinotUIEntity:AppIconEntityTreatment"),
                null
        ));

        for (NetflixUiDeclutter.TabKind tab : NetflixUiDeclutter.TabKind.values()) {
            assertFalse(NetflixUiDeclutter.shouldHideBottomTab(tab, NetflixUiDeclutter.Config.EMPTY));
            assertFalse(NetflixUiDeclutter.shouldHideBottomTab(tab, null));
        }
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(null, ALL_ENABLED));

        assertFalse(NetflixUiDeclutter.shouldHideTopChip("games", NetflixUiDeclutter.Config.EMPTY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("new&Hot", NetflixUiDeclutter.Config.EMPTY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("games", null));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip(null, ALL_ENABLED));
    }

    @Test
    public void pageRootGuardNeverHidesPageElementsEvenWhenAllEnabled() {
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "Page:PinotPageData",
                "popularGames",
                List.of("PinotUIEntity:AppIconEntityTreatment"),
                ALL_ENABLED
        ));
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "Page:PinotLolomoPage",
                "mostWatched",
                List.of(
                        "PinotUIEntity:PinotBillboardEntityTreatment",
                        "PinotUIEntity:PinotVerticalClipEntityTreatment",
                        "PinotUIEntity:PinotRankedBoxshotEntityTreatment"
                ),
                ALL_ENABLED
        ));
    }

    @Test
    public void normalContentRowsAndChipsRemainVisibleWhenAllEnabled() {
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "continueWatching",
                List.of("PinotUIEntity:PinotBoxshotEntityTreatment"),
                ALL_ENABLED
        ));
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "myList",
                Collections.emptyList(),
                ALL_ENABLED
        ));
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                null,
                null,
                ALL_ENABLED
        ));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("tv", ALL_ENABLED));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("movies", ALL_ENABLED));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("categories", ALL_ENABLED));
    }

    @Test
    public void hideGamesToggleFiltersGamesRowsTabsAndChipIndependently() {
        // Feature matches
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "popularGames",
                List.of("PinotUIEntity:PinotBoxshotEntityTreatment"),
                GAMES_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotStandardSectionTreatment",
                "gamesBillboard",
                Collections.emptyList(),
                GAMES_ONLY
        ));
        // Entity treatment matches (both elementType and childTypes)
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                null,
                List.of("PinotUIEntity:AppIconEntityTreatment"),
                GAMES_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotUIEntity:ContinueGameplayEntityTreatment",
                null,
                null,
                GAMES_ONLY
        ));

        // Bottom tab & top chip
        assertTrue(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.GAMES, GAMES_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.CLIPS, GAMES_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.NEW_AND_HOT, GAMES_ONLY));

        assertTrue(NetflixUiDeclutter.shouldHideTopChip("games", GAMES_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("new&Hot", GAMES_ONLY));

        // Does not hide other categories
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotBillboardSectionTreatment",
                null,
                List.of("PinotUIEntity:PinotBillboardEntityTreatment"),
                GAMES_ONLY
        ));
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "mostWatched",
                List.of("PinotUIEntity:PinotRankedBoxshotEntityTreatment"),
                GAMES_ONLY
        ));
    }

    @Test
    public void hideClipsToggleFiltersClipsRowsAndTabIndependently() {
        // Feature matches
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "verticalClipSingleModule",
                Collections.emptyList(),
                CLIPS_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "configbased_memberbookmarks",
                Collections.emptyList(),
                CLIPS_ONLY
        ));
        // Entity treatment matches
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                null,
                List.of("PinotUIEntity:PinotVerticalClipEntityTreatment"),
                CLIPS_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotUIEntity:PinotMomentsEntityTreatment",
                null,
                null,
                CLIPS_ONLY
        ));

        // Bottom tab
        assertTrue(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.CLIPS, CLIPS_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.GAMES, CLIPS_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.NEW_AND_HOT, CLIPS_ONLY));

        // Top chips untouched
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("games", CLIPS_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("new&Hot", CLIPS_ONLY));

        // Does not hide Games rows
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "popularGames",
                List.of("PinotUIEntity:AppIconEntityTreatment"),
                CLIPS_ONLY
        ));
    }

    @Test
    public void hideBillboardToggleFiltersBillboardSectionAndEntityIndependently() {
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotBillboardSectionTreatment",
                null,
                Collections.emptyList(),
                BILLBOARD_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:CustomHeroSection",
                null,
                List.of("PinotUIEntity:PinotBillboardEntityTreatment"),
                BILLBOARD_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotUIEntity:PinotBillboardEntityTreatment",
                null,
                null,
                BILLBOARD_ONLY
        ));

        // Bottom tabs & top chips untouched
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.GAMES, BILLBOARD_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.CLIPS, BILLBOARD_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.NEW_AND_HOT, BILLBOARD_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("games", BILLBOARD_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("new&Hot", BILLBOARD_ONLY));

        // Does not hide promo banners or Top 10
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotBannerSectionTreatment",
                "comingSoon",
                Collections.emptyList(),
                BILLBOARD_ONLY
        ));
    }

    @Test
    public void hideNewAndHotToggleFiltersNewAndHotTabAndChipIndependently() {
        assertTrue(NetflixUiDeclutter.shouldHideBottomTab(
                NetflixUiDeclutter.TabKind.NEW_AND_HOT, NEW_AND_HOT_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(
                NetflixUiDeclutter.TabKind.GAMES, NEW_AND_HOT_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(
                NetflixUiDeclutter.TabKind.CLIPS, NEW_AND_HOT_ONLY));

        assertTrue(NetflixUiDeclutter.shouldHideTopChip("new&Hot", NEW_AND_HOT_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("games", NEW_AND_HOT_ONLY));

        // Does not hide DEPP feed rows
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "comingSoon",
                List.of("PinotUIEntity:PinotBoxshotEntityTreatment"),
                NEW_AND_HOT_ONLY
        ));
    }

    @Test
    public void hidePromoRowsToggleFiltersBannersTudumUnentitledAndPromoFeaturesIndependently() {
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotBannerSectionTreatment",
                null,
                Collections.emptyList(),
                PROMO_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                null,
                List.of("PinotUIEntity:PinotTudumEntityTreatment"),
                PROMO_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                null,
                List.of("PinotUIEntity:PinotUnentitledUpsellEntityTreatment"),
                PROMO_ONLY
        ));
        for (String promoFeature : new String[]{"comingSoon", "reminders", "trailers"}) {
            assertTrue(
                    "Expected promo feature to be hidden: " + promoFeature,
                    NetflixUiDeclutter.shouldHideDeppElement(
                            "PinotCarouselSection:PinotStandardSectionTreatment",
                            promoFeature,
                            List.of("PinotUIEntity:PinotBoxshotEntityTreatment"),
                            PROMO_ONLY
                    )
            );
        }

        // Bottom tabs & top chips untouched
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.GAMES, PROMO_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.CLIPS, PROMO_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.NEW_AND_HOT, PROMO_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("games", PROMO_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("new&Hot", PROMO_ONLY));

        // Does not hide Top 10 rows
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "mostWatched",
                List.of("PinotUIEntity:PinotRankedBoxshotEntityTreatment"),
                PROMO_ONLY
        ));
    }

    @Test
    public void hideTopTenRowsToggleFiltersMostWatchedAndRankedBoxshotsIndependently() {
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                "mostWatched",
                List.of("PinotUIEntity:PinotBoxshotEntityTreatment"),
                TOP_TEN_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotStandardSectionTreatment",
                null,
                List.of("PinotUIEntity:PinotRankedBoxshotEntityTreatment"),
                TOP_TEN_ONLY
        ));
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotUIEntity:PinotRankedBoxshotEntityTreatment",
                null,
                null,
                TOP_TEN_ONLY
        ));

        // Bottom tabs & top chips untouched
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.GAMES, TOP_TEN_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.CLIPS, TOP_TEN_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideBottomTab(NetflixUiDeclutter.TabKind.NEW_AND_HOT, TOP_TEN_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("games", TOP_TEN_ONLY));
        assertFalse(NetflixUiDeclutter.shouldHideTopChip("new&Hot", TOP_TEN_ONLY));

        // Does not hide normal or promo rows
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotBannerSectionTreatment",
                "comingSoon",
                Collections.emptyList(),
                TOP_TEN_ONLY
        ));
    }

    // -------------------------------------------------------------------------
    // Protected BottomTab Runtime Guard (Home / My Netflix / Search)
    // -------------------------------------------------------------------------

    private enum SyntheticAppView {
        browseTitles,
        gamesTab,
        verticalVideoFeedTab,
        newsFeed,
        myNetflix,
        search
    }

    private enum SyntheticCommandValue {
        HomeCommand,
        GamesTabCommand,
        ViewVerticalVideoFeedCommand,
        NewsFeedCommand,
        MyNetflixCommand,
        SearchCommand
    }

    private static abstract class BottomTab {
        public static abstract class Name {
            public static final class Home extends Name {
                public static final Home INSTANCE = new Home();
            }

            public static final class VerticalVideoFeed extends Name {
                public static final VerticalVideoFeed INSTANCE = new VerticalVideoFeed();
            }

            public static final class Games extends Name {
                public static final Games INSTANCE = new Games();
            }

            public static final class UpNext extends Name {
                public static final UpNext INSTANCE = new UpNext();
            }

            public static final class MyNetflix extends Name {
                public static final MyNetflix INSTANCE = new MyNetflix();
            }

            public static final class Search extends Name {
                public static final Search INSTANCE = new Search();
            }
        }
    }

    private interface SyntheticBottomTabContract {
        boolean b();

        BottomTab.Name g();

        SyntheticAppView c();

        SyntheticCommandValue a();
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfHomeTab implements SyntheticBottomTabContract {
        @Override
        public boolean b() {
            return true;
        }

        @Override
        public BottomTab.Name g() {
            return BottomTab.Name.Home.INSTANCE;
        }

        @Override
        public SyntheticAppView c() {
            return SyntheticAppView.browseTitles;
        }

        @Override
        public SyntheticCommandValue a() {
            return SyntheticCommandValue.HomeCommand;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfGamesTab implements SyntheticBottomTabContract {
        @Override
        public boolean b() {
            return true;
        }

        @Override
        public BottomTab.Name g() {
            return BottomTab.Name.Games.INSTANCE;
        }

        @Override
        public SyntheticAppView c() {
            return SyntheticAppView.gamesTab;
        }

        @Override
        public SyntheticCommandValue a() {
            return SyntheticCommandValue.GamesTabCommand;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfClipsVerticalVideoFeedTab
            implements SyntheticBottomTabContract {
        @Override
        public boolean b() {
            return true;
        }

        @Override
        public BottomTab.Name g() {
            return BottomTab.Name.VerticalVideoFeed.INSTANCE;
        }

        @Override
        public SyntheticAppView c() {
            return SyntheticAppView.verticalVideoFeedTab;
        }

        @Override
        public SyntheticCommandValue a() {
            return SyntheticCommandValue.ViewVerticalVideoFeedCommand;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfNameOnlyVerticalVideoFeedTab
            implements SyntheticBottomTabContract {
        @Override
        public boolean b() {
            return true;
        }

        @Override
        public BottomTab.Name g() {
            return BottomTab.Name.VerticalVideoFeed.INSTANCE;
        }

        @Override
        public SyntheticAppView c() {
            return null;
        }

        @Override
        public SyntheticCommandValue a() {
            return null;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfUpNextTab implements SyntheticBottomTabContract {
        @Override
        public boolean b() {
            return true;
        }

        @Override
        public BottomTab.Name g() {
            return BottomTab.Name.UpNext.INSTANCE;
        }

        @Override
        public SyntheticAppView c() {
            return SyntheticAppView.newsFeed;
        }

        @Override
        public SyntheticCommandValue a() {
            return SyntheticCommandValue.NewsFeedCommand;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfMyNetflixTab implements SyntheticBottomTabContract {
        private final SyntheticAppView appView = SyntheticAppView.myNetflix;

        @Override
        public boolean b() {
            return true;
        }

        @Override
        public BottomTab.Name g() {
            return BottomTab.Name.MyNetflix.INSTANCE;
        }

        @Override
        public SyntheticAppView c() {
            return appView;
        }

        @Override
        public SyntheticCommandValue a() {
            return SyntheticCommandValue.MyNetflixCommand;
        }
    }

    @SuppressWarnings("unused")
    private static final class SyntheticObfSearchTab implements SyntheticBottomTabContract {
        @Override
        public boolean b() {
            return true;
        }

        @Override
        public BottomTab.Name g() {
            return BottomTab.Name.Search.INSTANCE;
        }

        @Override
        public SyntheticAppView c() {
            return SyntheticAppView.search;
        }

        @Override
        public SyntheticCommandValue a() {
            return SyntheticCommandValue.SearchCommand;
        }
    }

    @Test
    public void protectedBottomTabGuardBlocksHomeMyNetflixAndSearchWhileAllowingHideableTabs() {
        // String signal checks
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabSignal("browseTitles"));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabSignal("HomeCommand"));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabSignal("Home"));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabSignal("BottomTab$Name$Home"));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabSignal("myNetflix"));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabSignal("My Netflix"));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabSignal("search"));

        assertFalse(NetflixUiDeclutter.isProtectedBottomTabSignal("gamesTab"));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabSignal("GamesTabCommand"));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabSignal("Games"));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabSignal("VerticalVideoFeed"));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabSignal("verticalVideoFeedTab"));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabSignal("newsFeed"));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabSignal("UpNext"));

        // Runtime object inspection (even under obfuscated class/method names)
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabObject(new SyntheticObfHomeTab()));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabObject(new SyntheticObfMyNetflixTab()));
        assertTrue(NetflixUiDeclutter.isProtectedBottomTabObject(new SyntheticObfSearchTab()));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabObject(new SyntheticObfGamesTab()));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabObject(
                new SyntheticObfClipsVerticalVideoFeedTab()));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabObject(new SyntheticObfUpNextTab()));
        assertFalse(NetflixUiDeclutter.isProtectedBottomTabObject(null));
    }

    @Test
    public void classifyBottomTabRecognizes9961VerticalVideoFeedAndProtectsSystemTabs() {
        assertEquals(
                NetflixUiDeclutter.TabKind.CLIPS,
                NetflixUiDeclutter.tabKindFromSignal(SyntheticAppView.verticalVideoFeedTab)
        );
        assertEquals(
                NetflixUiDeclutter.TabKind.CLIPS,
                NetflixUiDeclutter.tabKindFromSignal(
                        SyntheticCommandValue.ViewVerticalVideoFeedCommand)
        );
        assertEquals(
                NetflixUiDeclutter.TabKind.CLIPS,
                NetflixUiDeclutter.tabKindFromSignal("fastLaughsTab")
        );
        assertEquals(
                NetflixUiDeclutter.TabKind.CLIPS,
                NetflixUiDeclutter.tabKindFromSignal(BottomTab.Name.VerticalVideoFeed.INSTANCE)
        );

        assertEquals(
                NetflixUiDeclutter.TabKind.CLIPS,
                NetflixUiDeclutter.classifyBottomTab(
                        new SyntheticObfClipsVerticalVideoFeedTab(),
                        SyntheticBottomTabContract.class)
        );
        assertEquals(
                NetflixUiDeclutter.TabKind.CLIPS,
                NetflixUiDeclutter.classifyBottomTab(
                        new SyntheticObfNameOnlyVerticalVideoFeedTab(),
                        SyntheticBottomTabContract.class)
        );
        assertEquals(
                NetflixUiDeclutter.TabKind.GAMES,
                NetflixUiDeclutter.classifyBottomTab(
                        new SyntheticObfGamesTab(),
                        SyntheticBottomTabContract.class)
        );
        assertEquals(
                NetflixUiDeclutter.TabKind.NEW_AND_HOT,
                NetflixUiDeclutter.classifyBottomTab(
                        new SyntheticObfUpNextTab(),
                        SyntheticBottomTabContract.class)
        );

        // Protected system tabs must never be classified as hideable.
        assertNull(NetflixUiDeclutter.classifyBottomTab(
                new SyntheticObfHomeTab(), SyntheticBottomTabContract.class));
        assertNull(NetflixUiDeclutter.classifyBottomTab(
                new SyntheticObfMyNetflixTab(), SyntheticBottomTabContract.class));
        assertNull(NetflixUiDeclutter.classifyBottomTab(
                new SyntheticObfSearchTab(), SyntheticBottomTabContract.class));
    }

    @Test
    public void depp9961ClipsPlaygroundSpotlightAndPromoTypesMatchExpectedTogglesAndPreserveSafeRows() {
        // 9.96.1 "Just clips. No frills." single-module Clips card
        assertTrue(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotSingleItemSection:PinotVerticalClipSingleModuleSectionTreatment",
                "verticalClipSingleModule",
                List.of("PinotUIEntity:PinotVerticalClipSingleModuleEntityTreatment"),
                CLIPS_ONLY
        ));

        // 9.96.1 Games & Playground treatments under hideGames
        for (String gamesType : new String[]{
                "PinotUIEntity:PinotMobileAppIconSpotlightEntityTreatment",
                "PinotCarouselSection:PinotPlaygroundAppSectionTreatment",
                "PinotUIEntity:PinotPlayGameBillboardEntityTreatment",
                "PinotUIEntity:PinotGamesEducationBillboardEntityTreatment",
                "PinotUIEntity:PinotKidsGameTreatment",
                "PinotUIEntity:PinotMobileGamePromoScreensaverEntityTreatment",
                "PinotUIEntity:PinotGenericMobileGamesPromoScreensaverEntityTreatment"
        }) {
            assertTrue(
                    "Expected hideGames to hide " + gamesType,
                    NetflixUiDeclutter.shouldHideDeppElement(gamesType, null, null, GAMES_ONLY)
            );
        }

        // 9.96.1 Playground / Destination / Education Billboard promos under hidePromoRows
        for (String promoType : new String[]{
                "PinotUIEntity:PinotEmphasizedDestinationEntityTreatment",
                "PinotUIEntity:PinotCreatorEmphasizedDestinationEntityTreatment",
                "PinotUIEntity:PinotGamesEducationBillboardEntityTreatment",
                "PinotUIEntity:PinotStandardEducationBillboardEntityTreatment",
                "PinotCarouselSection:PinotPlaygroundAppSectionTreatment"
        }) {
            assertTrue(
                    "Expected hidePromoRows to hide " + promoType,
                    NetflixUiDeclutter.shouldHideDeppElement(promoType, null, null, PROMO_ONLY)
            );
        }

        // Safety: do NOT blindly hide entitled entrypoint headers or empty layout containers.
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotCarouselSection:PinotEntitledEntrypointInHeaderSectionTreatment",
                null,
                List.of("PinotUIEntity:PinotBoxshotEntityTreatment"),
                ALL_ENABLED
        ));
        assertFalse(NetflixUiDeclutter.shouldHideDeppElement(
                "PinotHawkinsFlexLayout:PinotEmptySectionTreatment",
                null,
                Collections.emptyList(),
                ALL_ENABLED
        ));
    }
}
