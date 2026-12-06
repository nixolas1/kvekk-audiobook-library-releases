package app.mybooks.data

enum class PlayerTime(val label: String) {
    CHAPTER_ELAPSED("Chapter elapsed"),
    CHAPTER_REMAINING("Chapter remaining"),
    CHAPTER_DURATION("Chapter duration"),
    BOOK_ELAPSED("Book elapsed"),
    BOOK_REMAINING("Book remaining"),
    BOOK_DURATION("Book duration"),
    HIDDEN("Nothing"),
}
