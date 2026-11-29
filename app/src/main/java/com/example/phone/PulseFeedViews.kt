package com.example.phone

internal enum class PulseFeedView(val label: String) {
    FOR_YOU("For You"),
    FOLLOWING("Following"),
    TRENDING("Trending")
}

/** No hidden engagement or additional model calls: trend ranking uses local visible interactions. */
internal fun StoryPhoneActions.FeedChannel.postsFor(view: PulseFeedView): List<StoryPhoneActions.FeedPost> =
    when (view) {
        PulseFeedView.FOR_YOU -> posts
        PulseFeedView.FOLLOWING -> {
            val followedIds = accounts.asSequence().filter { it.following }.map { it.id }.toHashSet()
            posts.filter { it.accountId in followedIds }
        }
        PulseFeedView.TRENDING -> posts.filter { it.likes > 0 || it.replies.isNotEmpty() }
            .sortedByDescending { it.likes.toLong() + it.replies.size }
    }
