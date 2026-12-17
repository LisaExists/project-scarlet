package dev.projectscarlet.hooks;

/**
 * Stable symbolic keys used by the runtime discovery engine and feature hook consumers.
 *
 * <p>These are cache keys, not Netflix class/member names. Values are semantic identifiers
 * owned by Project Scarlet. Resolved runtime objects live in {@link NetflixRuntimeTargets}.
 */
public final class NetflixRuntimeSymbols {
    public static final String SYM_VOD_AD_BLOCKER_CLASS = "vodAdBlockerClass";
    public static final String SYM_VOD_AD_BLOCKER_METHOD = "vodAdBlockerMethod";
    public static final String SYM_VOD_AD_SEGMENT_CLASS = "vodAdSegmentClass";
    public static final String SYM_VOD_AD_PLAYGRAPH_CLASS = "vodAdPlaygraphClass";
    public static final String SYM_PAUSE_AD_EVENT_CLASS = "pauseAdEventClass";
    public static final String SYM_PAUSE_AD_METADATA_CLASS = "pauseAdMetadataClass";
    public static final String SYM_AD_BREAK_CALLBACK_CLASS = "adBreakCallbackClass";
    public static final String SYM_AD_BREAK_CALLBACK_CLASS_PREFIX = "adBreakCallbackImplementation";
    public static final String SYM_AD_BREAK_RESULT_ENVELOPE_CLASS = "adBreakResultEnvelopeClass";
    public static final String SYM_AD_PLAYGRAPH_BROKER_CLASS = "adPlaygraphBrokerClass";
    public static final String SYM_HAWKINS_COLOR_CLASS = "hawkinsColorClass";
    public static final String SYM_HAWKINS_COLOR_METHOD = "hawkinsColorMethod";
    public static final String SYM_HAWKINS_COLOR_MAP_CLASS = "hawkinsColorMapClass";
    public static final String SYM_HAWKINS_COLOR_MAP_METHOD = "hawkinsColorMapMethod";
    public static final String SYM_HAWKINS_VIEW_COLOR_CLASS = "hawkinsViewColorClass";
    public static final String SYM_HAWKINS_VIEW_COLOR_METHOD_SINGLE = "hawkinsViewColorMethodSingle";
    public static final String SYM_HAWKINS_VIEW_COLOR_METHOD_MULTI = "hawkinsViewColorMethodMulti";
    public static final String SYM_HAWKINS_DIMEN_CLASS = "hawkinsDimenClass";
    public static final String SYM_HAWKINS_DIMEN_COMPOSE_METHOD = "hawkinsDimenComposeMethod";
    public static final String SYM_HAWKINS_DIMEN_VIEW_METHOD = "hawkinsDimenViewMethod";
    public static final String SYM_HAWKINS_TYPOGRAPHY_CLASS = "hawkinsTypographyClass";
    public static final String SYM_HAWKINS_TYPOGRAPHY_METHOD = "hawkinsTypographyMethod";
    public static final String SYM_HAWKINS_VIEW_TYPOGRAPHY_CLASS = "hawkinsViewTypographyClass";
    public static final String SYM_HAWKINS_VIEW_TYPOGRAPHY_METHOD = "hawkinsViewTypographyMethod";
    public static final String SYM_COMPOSE_TEXT_STYLE_CLASS = "composeTextStyleClass";
    public static final String SYM_COMPOSE_TEXT_STYLE_SPAN_FIELD = "composeTextStyleSpanField";
    public static final String SYM_COMPOSE_TEXT_STYLE_PARA_FIELD = "composeTextStyleParaField";
    public static final String SYM_COMPOSE_TEXT_STYLE_COPY_METHOD = "composeTextStyleCopyMethod";
    public static final String SYM_COMPOSE_FONT_WEIGHT_CLASS = "composeFontWeightClass";
    public static final String SYM_COMPOSE_FONT_WEIGHT_VALUE_FIELD = "composeFontWeightValueField";
    public static final String SYM_COMPOSE_FONT_FAMILY_CLASS = "composeFontFamilyClass";
    public static final String SYM_COMPOSE_TEXT_UNIT_CLASS = "composeTextUnitClass";
    public static final String SYM_COMPOSE_SNAPSHOT_FACTORY_CLASS = "composeSnapshotFactoryClass";
    public static final String SYM_COMPOSE_SNAPSHOT_FACTORY_METHOD = "composeSnapshotFactoryMethod";
    public static final String SYM_COMPOSE_SNAPSHOT_STATE_CLASS = "composeSnapshotStateClass";
    public static final String SYM_COMPOSE_SNAPSHOT_STATE_METHOD = "composeSnapshotStateMethod";
    public static final String SYM_COMPOSE_SNAPSHOT_STATE_SET_METHOD = "composeSnapshotStateSetMethod";
    public static final String SYM_COMPOSE_CORNER_CLASS = "composeCornerClass";
    public static final String SYM_COMPOSE_CORNER_METHOD = "composeCornerMethod";
    public static final String SYM_COMPOSE_CORNER_DP_FIELD = "composeCornerDpField";
    public static final String SYM_COMPOSE_SHAPE_FACTORY_CLASS = "composeShapeFactoryClass";
    public static final String SYM_COMPOSE_BORDER_NODE_CLASS = "composeBorderNodeClass";
    public static final String SYM_COMPOSE_BORDER_MOD_CLASS = "composeBorderModClass";
    public static final String SYM_COMPOSE_BORDER_STROKE_FACTORY_CLASS = "composeBorderStrokeFactoryClass";
    public static final String SYM_COMPOSE_SPACED_BY_CLASS = "composeSpacedByClass";
    public static final String SYM_COMPOSE_PADDING_ELEMENT_CLASS = "composePaddingElementClass";
    public static final String SYM_COMPOSE_PADDING_VALUES_CLASS = "composePaddingValuesClass";
    public static final String SYM_EPOXY_SPACING_DECORATOR_CLASS = "epoxySpacingDecoratorClass";
    public static final String SYM_VIEW_OUTLINE_HELPER_CLASS = "viewOutlineHelperClass";
    public static final String SYM_VIEW_OUTLINE_PROVIDER_CLASS = "viewOutlineProviderClass";
    public static final String SYM_VIEW_OUTLINE_RADIUS_FIELD = "viewOutlineRadiusField";
    public static final String SYM_VIEW_OUTLINE_TOP_ONLY_FIELD = "viewOutlineTopOnlyField";
    public static final String SYM_VIEW_OUTLINE_BOTTOM_ONLY_FIELD = "viewOutlineBottomOnlyField";
    public static final String SYM_NETFLIX_BUTTON_OUTLINE_CLASS = "netflixButtonOutlineClass";
    public static final String SYM_NETFLIX_BUTTON_VIEW_CLASS = "netflixButtonViewClass";
    public static final String SYM_NETFLIX_BUTTON_ATTRS_CLASS = "netflixButtonAttrsClass";
    public static final String SYM_NETFLIX_BUTTON_DRAWABLE_CLASS = "netflixButtonDrawableClass";
    public static final String SYM_NETFLIX_CARD_OUTLINE_CLASS = "netflixCardOutlineClass";
    public static final String SYM_NETFLIX_IMAGE_BORDER_CLASS = "netflixImageBorderClass";
    public static final String SYM_NETFLIX_TEXT_VIEW_CLASS = "netflixTextViewClass";
    public static final String SYM_PLAYER_ACTIVITY_CLASS = "playerActivityClass";
    public static final String SYM_PLAYER_OVERLAY_HOST_CLASS = "playerOverlayHostClass";
    public static final String SYM_PLAYER_AUX_HOST_CLASS = "playerAuxHostClass";
    public static final String SYM_PLAYER_VIDEO_SURFACE_CLASS = "playerVideoSurfaceClass";
    public static final String SYM_PLAYER_VIDEO_CANVAS_CLASS = "playerVideoCanvasClass";
    public static final String SYM_DEPP_ELEMENT_BASE_CLASS = "deppElementBaseClass";
    public static final String SYM_PINOT_SERVER_ELEMENT_CLASS = "pinotServerElementClass";
    public static final String SYM_DEPP_ELEMENT_TYPE_METHOD = "deppElementTypeMethod";
    public static final String SYM_DEPP_ELEMENT_DATA_METHOD = "deppElementDataMethod";
    public static final String SYM_DEPP_CONTAINER_INTERFACE = "deppContainerInterface";
    public static final String SYM_DEPP_CONTAINER_CHILDREN_METHOD = "deppContainerChildrenMethod";
    public static final String SYM_DEPP_FILTER_REGISTRY_CLASS = "deppFilterRegistryClass";
    public static final String SYM_DEPP_FILTER_SKIP_METHOD = "deppFilterSkipMethod";
    public static final String SYM_PINOT_SECTION_DATA_CLASS = "pinotSectionDataClass";
    public static final String SYM_PINOT_LOGGING_DATA_CLASS = "pinotLoggingDataClass";
    public static final String SYM_PINOT_SECTION_LOGGING_FIELD = "pinotSectionLoggingField";
    public static final String SYM_PINOT_LOGGING_FEATURE_FIELD = "pinotLoggingFeatureField";
    public static final String SYM_BILLBOARD_BG_CONTROLLER_CLASS = "billboardBgControllerClass";
    public static final String SYM_BILLBOARD_UI_BG_CLASS = "billboardUiBgClass";
    public static final String SYM_BOTTOM_TAB_GAMES_CLASS = "bottomTabGamesClass";
    public static final String SYM_BOTTOM_TAB_CLIPS_CLASS = "bottomTabClipsClass";
    public static final String SYM_BOTTOM_TAB_UP_NEXT_CLASS = "bottomTabUpNextClass";
    public static final String SYM_BOTTOM_TAB_VISIBLE_METHOD = "bottomTabVisibleMethod";
    public static final String SYM_BOTTOM_TAB_INTERFACE_CLASS = "bottomTabInterfaceClass";
    public static final String SYM_BOTTOM_TAB_IMPLEMENTATION_CLASS_PREFIX = "bottomTabImplementation";
    public static final String SYM_CONTENT_BAR_BUILDER_CLASS = "contentBarBuilderClass";
    public static final String SYM_CONTENT_BAR_BUILDER_METHOD = "contentBarBuilderMethod";
    public static final String SYM_GENRE_ITEM_IDENTIFIER_METHOD = "genreItemIdentifierMethod";
    public static final String SYM_MOMENTS_FEATURES_CLASS = "momentsFeaturesClass";
    public static final String SYM_MOMENTS_FEATURES_ENABLED_METHOD = "momentsFeaturesEnabledMethod";
    public static final String SYM_PLAYER_FEATURE_FLAGS_BUILDER_CLASS = "playerFeatureFlagsBuilderClass";
    public static final String SYM_PLAYER_FEATURE_FLAGS_BUILDER_METHOD = "playerFeatureFlagsBuilderMethod";
    public static final String SYM_PLAYER_FEATURE_FLAGS_CLASS = "playerFeatureFlagsClass";
    public static final String SYM_PLAYER_FEATURE_FLAGS_CONSTRUCTOR = "playerFeatureFlagsConstructor";
    public static final String SYM_PLAYER_FEATURE_FLAGS_MOMENTS_FIELD = "playerFeatureFlagsMomentsField";
    public static final String SYM_PLAYER_FEATURE_FLAGS_ADS_MOMENTS_FIELD = "playerFeatureFlagsAdsMomentsField";
    public static final String SYM_PLAYER_UI_STATE_CLASS = "playerUiStateClass";
    public static final String SYM_PLAYER_TOP_BAR_STATE_CLASS = "playerTopBarStateClass";
    public static final String SYM_PLAYER_THUMBS_INPUT_CLASS = "playerThumbsInputClass";
    public static final String SYM_PLAYER_CONTENT_ADVISORY_STATE_CLASS = "playerContentAdvisoryStateClass";
    public static final String SYM_PLAYER_BRIGHTNESS_SLIDER_STATE_CLASS = "playerBrightnessSliderStateClass";
    public static final String SYM_PLAYER_BRIGHTNESS_CHANGED_EVENT_CLASS = "playerBrightnessChangedEventClass";
    public static final String SYM_PLAYER_STARTED_EVENT_CLASS = "playerStartedEventClass";
    public static final String SYM_PLAYER_SVOD_EXPERIENCE_CLASS = "playerSvodExperienceClass";
    public static final String SYM_PLAYER_INTERRUPTER_EXPERIENCE_CLASS = "playerInterrupterExperienceClass";
    public static final String SYM_PLAYER_NEXT_EPISODE_SEAMLESS_CLASS = "playerNextEpisodeSeamlessClass";
    public static final String SYM_PLAYER_SKIP_CREDITS_CLICK_EVENT_CLASS = "playerSkipCreditsClickEventClass";
    public static final String SYM_PLAYER_CONTINUE_WATCHING_CLICK_EVENT_CLASS = "playerContinueWatchingClickEventClass";
    public static final String SYM_PLAYER_NEXT_EPISODE_CLICK_EVENT_CLASS = "playerNextEpisodeClickEventClass";
    public static final String SYM_PLAYER_WATCH_CREDITS_CLICK_EVENT_CLASS = "playerWatchCreditsClickEventClass";

    private NetflixRuntimeSymbols() {
        throw new AssertionError("No instances");
    }
}
