package com.ryan.xyzcar.ui

/** 订阅页更新流筛选（D7：移除与「未听 + 在听」重叠的「正在听」，跨端在听保留在「我的 → 收听历史」） */
enum class SubsFeedFilter(val label: String) {
    Todo("未听 + 在听"),
    All("全部"),
}

/** 订阅页主视图：单集更新流 / 订阅节目封面墙（一体平级切换，默认回到更新流） */
enum class SubsView { Feed, Shows }

/** 发现页合并后的三大模式（D6：默认停在「为你推荐」） */
enum class DiscoverMode(val label: String) {
    ForYou("为你推荐"),
    Square("热门榜单"),
    Categories("分类"),
}

/** 订阅页单行工具栏自适应折叠阈值（内容逻辑宽 < 600dp 时，将更新流筛选折叠为大触控单选胶囊） */
const val SUBS_COMPACT_BAR_DP = 600f

fun isCompactSubsBar(contentWidthDp: Float): Boolean = contentWidthDp < SUBS_COMPACT_BAR_DP

fun tabTransitionDir(from: Tab, to: Tab): NavDir =
    if (to.ordinal >= from.ordinal) NavDir.TabDown else NavDir.TabUp
