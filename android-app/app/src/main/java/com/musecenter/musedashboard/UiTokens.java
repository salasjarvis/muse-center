package com.musecenter.musedashboard;

/**
 * 共享设计令牌（~/workspace/apps/shared-design/DESIGN-SPEC.md 落地，2026-12-25 令牌化）。
 * 页面只用语义角色（surface / container / onSurface / primary / danger…），不写死颜色；
 * 写死颜色只允许出现在这里与 res/values/colors.xml（图标品牌色除外）。
 * 规范背景浅灰 #F7F7F7 与用户「不用灰」冲突时以用户为准：中性色一律带紫调，
 * 不用纯中性灰（旧 6B7280/9CA3AF/8E8E93/64748B 已换成紫调 STATE_OFF/STATE_UNKNOWN）。
 * 主色克制单色（紫），危险红只用于危险/失败，成功绿/警告橙只用于状态；
 * 一页一个主色一个主按钮，不新增渐变大色块（顶栏既有紫渐变收进 headerGradient）。
 */
final class UiTokens {
    private UiTokens(){}

    // ---- 品牌主色与顶栏（深浅模式顶栏均为紫，文字恒为白/浅紫，对比安全）----
    static final int PRIMARY = 0xFF5B4BD6;
    static final int ON_PRIMARY = 0xFFFFFFFF;
    static final int PRIMARY_DARK = 0xFF3B2E8F;
    static final int PRIMARY_DEEP = 0xFF2C2760;
    static final int PRIMARY_MID = 0xFF6D5CE0;
    static final int PRIMARY_SOFT = 0xFF8B7CF0;
    static final int PRIMARY_LIGHT = 0xFF8B5CF6;
    static final int HEADER_START = 0xFF4B3FA0;
    static final int ON_HEADER = 0xFFFFFFFF;
    static final int ON_HEADER_SUB = 0xFFD9D2FF;
    static final int ON_HEADER_SOFT = 0xFFE9DEFF;
    static final int HEADER_BUTTON_BG = 0xFFFFFFFF;   // 顶栏白按钮，配 PRIMARY_DARK 字
    static final int SECONDARY = 0xFF006A6A;
    static final int TERTIARY = 0xFF9A4A00;
    static final int ERROR = 0xFFBA1A1A;

    // ---- 状态色（克制：只表状态，不做装饰）----
    static final int DANGER = 0xFFE11D48;
    static final int DANGER_DARK = 0xFF9F1239;
    static final int ON_DANGER = 0xFFFFFFFF;
    static final int SUCCESS = 0xFF16A34A;
    static final int WARNING = 0xFFF59E0B;
    static final int WARNING_DARK = 0xFFB45309;
    static final int AMBER = 0xFFFFC24B;
    static final int TEAL = 0xFF0EA5A4;
    static final int TEAL_DARK = 0xFF0F766E;
    static final int TEAL_BRIGHT = 0xFF2DD4BF;
    static final int INFO = 0xFF2563EB;
    static final int ORANGE = 0xFFFF7A45;
    static final int PINK = 0xFFDB2777;
    static final int PURPLE = 0xFF9333EA;
    static final int CYAN = 0xFF0891B2;
    static final int STATE_OFF = 0xFF554E8A;       // 关闭/离线（紫调，不用中性灰）
    static final int STATE_UNKNOWN = 0xFF79747E;   // 未知（紫调，不用中性灰）

    // ---- 遮罩/涟漪/媒体 ----
    static final int TRANSPARENT = 0x00000000;
    static final int MASK = 0xFFFFFFFF;            // RippleDrawable mask，只作形状
    static final int OVERLAY_ON_DARK = 0x33FFFFFF;
    static final int OVERLAY_WHITE_40 = 0x66FFFFFF;
    static final int SCRIM = 0x22000000;
    static final int RIPPLE_PRIMARY = 0x1A5B4BD6;
    static final int PRIMARY_ALPHA = 0xAA5B4BD6;
    static final int ORB_PRIMARY_DARK = 0x2E5B4BD6;
    static final int ORB_PRIMARY_LIGHT = 0x2E8B5CF6;
    static final int ORB_TEAL = 0x260EA5A4;
    static final int ORB_ORANGE = 0x26FF7A45;
    static final int MEDIA_BG = 0xFF000000;        // 视频/图片舞台底，深浅一致
    static final int MEDIA_BG_SOFT = 0xFF111111;
    static final int MEDIA_STAGE = 0xFF0B0A14;
    static final int SHADOW = 0xFF000000;
    static final int NAV_SURFACE_DARK = 0xE61E1B33;
    static final int NAV_SURFACE_LIGHT = 0xE6FFFFFF;
    static final int NAV_SURFACE_DARK_SOLID = 0xF2211F26;
    static final int NAV_SURFACE_LIGHT_SOLID = 0xF2F3EDF7;

    /** 成员/账号区分色：一套克制色板轮换，不再各页自备。 */
    static final int[] ACCENTS = {PRIMARY, ORANGE, PINK, TEAL, INFO, WARNING, SUCCESS, PURPLE};

    // ---- 表面与文字（深浅成对，禁止白底白字/深底深字）----
    static int surface(boolean dark){ return dark ? 0xFF141218 : 0xFFFEF7FF; }
    static int surfaceContainerLowest(boolean dark){ return dark ? 0xFF0F0D13 : 0xFFFFFFFF; }
    static int surfaceContainerLow(boolean dark){ return dark ? 0xFF1D1B20 : 0xFFF7F2FA; }
    static int surfaceContainer(boolean dark){ return dark ? 0xFF211F26 : 0xFFF3EDF7; }
    static int surfaceContainerHigh(boolean dark){ return dark ? 0xFF2B2930 : 0xFFECE6F0; }
    static int surfaceContainerHighest(boolean dark){ return dark ? 0xFF36343B : 0xFFE6E0E9; }
    static int onSurface(boolean dark){ return dark ? 0xFFE6E0E9 : 0xFF1D1B20; }
    static int onSurfaceVariant(boolean dark){ return dark ? 0xFFCAC4D0 : 0xFF49454F; }
    static int outline(boolean dark){ return dark ? 0xFF938F99 : 0xFF79747E; }
    static int outlineVariant(boolean dark){ return dark ? 0xFF49454F : 0xFFCAC4D0; }
    static int primaryContainer(boolean dark){ return dark ? 0xFF4F378B : 0xFFE9DEFF; }
    static int onPrimaryContainer(boolean dark){ return dark ? 0xFFEADDFF : 0xFF21005D; }
    static int secondaryContainer(boolean dark){ return dark ? 0xFF334B4B : 0xFFCCE8E7; }
    static int onSecondaryContainer(boolean dark){ return dark ? 0xFFB2DFDB : 0xFF002020; }
    static int tertiaryContainer(boolean dark){ return dark ? 0xFF5C3200 : 0xFFFFDCBE; }
    static int onTertiaryContainer(boolean dark){ return dark ? 0xFFFFDCBE : 0xFF2C1600; }

    // ---- 语义容器/文字（状态 chip、选中、未读、顶栏按钮）----
    static int primaryText(boolean dark){ return dark ? ON_HEADER_SUB : PRIMARY_DARK; }
    static int warningText(boolean dark){ return dark ? AMBER : 0xFF92400E; }
    static int tealText(boolean dark){ return dark ? TEAL_BRIGHT : TEAL_DARK; }
    static int dangerText(boolean dark){ return dark ? 0xFFFDA4AF : DANGER; }
    static int headerChip(boolean dark){ return dark ? PRIMARY_DEEP : PRIMARY_MID; }
    static int headerButtonBg(boolean dark){ return dark ? PRIMARY_DEEP : HEADER_BUTTON_BG; }
    static int headerButtonText(boolean dark){ return dark ? ON_HEADER : PRIMARY_DARK; }
    static int selectedContainer(boolean dark){ return dark ? 0xFF342B6B : 0xFFE3DEFF; }
    static int unreadContainer(boolean dark){ return dark ? 0xFF2A2150 : 0xFFEDE9FF; }
    static int trackContainer(boolean dark){ return dark ? 0xFF37325A : 0xFFDDD9F2; }
    static int progressTrack(boolean dark){ return dark ? PRIMARY_DEEP : 0xFFE7E3F8; }
    static int inputBarSurface(boolean dark){ return dark ? 0xFF1A1730 : 0xFFFFFFFF; }
    static int successContainer(boolean dark){ return dark ? 0xFF123524 : 0xFFDCFCE7; }
    static int successChip(boolean dark){ return dark ? 0xFF0B3D33 : 0xFFCCF5E8; }
    static int onSuccessChip(boolean dark){ return dark ? 0xFF6EE7C8 : 0xFF065F46; }
    static int tealChip(boolean dark){ return dark ? 0xFF123B33 : 0xFFDFF6EF; }
    static int onTealChip(boolean dark){ return dark ? 0xFF7CE8C8 : 0xFF06735C; }
    static int dangerContainer(boolean dark){ return dark ? 0xFF4A1220 : 0xFFFEE2E2; }
    static int onDangerContainer(boolean dark){ return dark ? 0xFFFDA4AF : 0xFFB91C1C; }
    static int warningContainer(boolean dark){ return dark ? 0xFF453008 : 0xFFFEF3C7; }
    static int onWarningContainer(boolean dark){ return dark ? 0xFFFCD34D : 0xFF92400E; }
    static int warningBanner(boolean dark){ return dark ? 0xFF453008 : 0xFFFFF3D6; }
    static int planChip(boolean dark){ return dark ? PRIMARY_DEEP : 0xFFE9E4FF; }
    static int onPlanChip(boolean dark){ return dark ? ON_HEADER_SUB : PRIMARY_DARK; }
    static int chartGrid(boolean dark){ return dark ? STATE_OFF : 0xFFD8D2F2; }
    static int chartLabel(boolean dark){ return dark ? 0xFFF2F0FF : 0xFF1C1B2E; }
    static int chartSubLabel(boolean dark){ return dark ? 0xFFD6D0F5 : 0xFF3F3D5C; }
    static int browserSurface(boolean dark){ return dark ? 0xFF17142B : 0xFFECEAF7; }
    // 聊天气泡（v2.9.46）：老板自发纯紫实色，不用渐变叠深绿状态区，避免深色下显棕；
    // 成员气泡冷紫黑，不用暖黑 surfaceContainerLow，避免黑里带棕。
    static int chatOwnBubble(boolean dark){ return PRIMARY; }
    static int chatOtherBubble(boolean dark){ return dark ? 0xFF232040 : 0xFFFFFFFF; }
    static int chatStatusChip(boolean dark, boolean own){
        return own ? OVERLAY_ON_DARK : tealChip(dark);
    }
    static int chatStatusText(boolean dark, boolean own){
        return own ? ON_HEADER_SUB : onTealChip(dark);
    }
    static int replyCardGradientStart(boolean dark, boolean failed){
        return failed ? (dark ? 0xFF33202E : 0xFFFFF1F2) : (dark ? 0xFF26214A : 0xFFFFFFFF);
    }
    static int replyCardGradientEnd(boolean dark, boolean failed){
        return failed ? (dark ? 0xFF1E1B33 : 0xFFFFFFFF) : (dark ? 0xFF1E1B33 : 0xFFF1EEFF);
    }

    // ---- 既有渐变收进令牌（不新增大色块）----
    static int[] headerGradient(boolean dark){
        return dark ? new int[]{0xFF241E45, PRIMARY_DARK, 0xFF17142B}
                    : new int[]{HEADER_START, PRIMARY, PRIMARY_LIGHT};
    }
    static int[] pageGradient(boolean dark){
        return dark ? new int[]{0xFF17142B, 0xFF1E1B33, 0xFF241E45}
                    : new int[]{0xFFDCD6F7, 0xFFECEAF7, 0xFFF3E8F7};
    }
    static int[] avatarGradient(boolean selected){
        return selected ? new int[]{ORANGE, DANGER, PRIMARY_LIGHT}
                        : new int[]{PRIMARY, PRIMARY_LIGHT, ORANGE};
    }

    /** Compact shape scale: moderate corners, no bloated cards/buttons. */
    static int radius(int requested){
        if(requested <= 0) return 0;
        if(requested >= 100) return requested;
        if(requested <= 8) return 8;
        if(requested <= 12) return 10;
        if(requested <= 16) return 12;
        if(requested <= 20) return 15;
        if(requested <= 26) return 18;
        return Math.round(requested * 0.82f);
    }

    /** Compact typography: readable, but titles/body no longer dominate the screen. */
    static float textSize(float requested){
        if(requested >= 28f) return 23f;
        if(requested >= 24f) return 20f;
        if(requested >= 20f) return 17.5f;
        if(requested >= 18f) return 16f;
        if(requested >= 16f) return 14.5f;
        if(requested >= 15f) return 14f;
        if(requested >= 14f) return 13.5f;
        if(requested >= 13f) return 12.5f;
        return Math.max(11.5f, requested);
    }
}
