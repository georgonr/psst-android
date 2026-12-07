/*
 * PSST (R-2701-UX, C/H): the help in the app links to the documentation on the web — no duplicated text.
 *
 *   index  https://psst.pro/docs/<lang>/          („Dokumentácia“ / “Documentation”)
 *   topic  https://psst.pro/docs/<lang>/<slug>    (the „Pomocník“ / “Help” list, „Viac v pomocníkovi“ links)
 *   lang   sk when the UI is Slovak, else en
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

object PsstHelp {
    const val BASE_URL = "https://psst.pro/docs/"

    /** The topics in the order of the help list (slugs of the docs site). */
    val TOPICS: List<String> = listOf(
        "first-steps",
        "account",
        "verification",
        "chats",
        "groups",
        "channels",
        "communities",
        "threads",
        "walkie-talkie",
        "calls",
        "round-video",
        "screen-protection",
        "welcome",
        "lora",
        "notifications",
        "desktop-web",
        "install",
        "privacy",
        "faq",
        "changelog",
    )

    /** `sk` for a Slovak UI, else `en`. */
    fun language(uiLanguage: String?): String = if (uiLanguage.equals("sk", ignoreCase = true)) "sk" else "en"

    fun indexUrl(uiLanguage: String?): String = BASE_URL + language(uiLanguage) + "/"

    fun topicUrl(uiLanguage: String?, slug: String): String = indexUrl(uiLanguage) + slug
}
