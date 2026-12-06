package app.mybooks.sources

private val libraryCreditSeparator = Regex("\\s*[,;]\\s*")
// Match only explicit, complete role suffixes, before punctuation normalization loses their boundary.
private val libraryContributorCredit = Regex(
    "\\s*(?:[-–—:]\\s*|[(\\[]\\s*)(?:translator|translated by|narrator|narrated by|" +
        "introduction(?: and notes)? by|foreword by|afterword by|editor|edited by|illustrator|illustrated by)\\.?\\s*[)\\]]?\\s*$",
    RegexOption.IGNORE_CASE,
)

/** Keep the complete author set; a shared coauthor alone never authorizes shared bulk actions. */
fun seriesAuthorIdentity(credits: String): List<String> = credits.split(libraryCreditSeparator)
    .filterNot { libraryContributorCredit.containsMatchIn(it) }
    .flatMap { LocalRecommender.authorsOf(withoutAuthorSuffix(it)) }
    .distinct().sorted()


/** Unknown credits do not establish shared series membership. */
fun sameSeriesAuthors(first: String, second: String): Boolean {
    val authors = seriesAuthorIdentity(first)
    return authors.isNotEmpty() && "unknown author" !in authors && authors == seriesAuthorIdentity(second)
}
