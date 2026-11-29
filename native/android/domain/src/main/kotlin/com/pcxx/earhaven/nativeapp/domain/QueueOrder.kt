package com.pcxx.earhaven.nativeapp.domain

fun playNextDestination(currentIndex: Int, itemIndex: Int, itemCount: Int): Int? {
    if (currentIndex !in 0 until itemCount || itemIndex !in 0 until itemCount) return null
    if (itemIndex == currentIndex || itemIndex == currentIndex + 1) return null
    return if (itemIndex < currentIndex) currentIndex else currentIndex + 1
}
