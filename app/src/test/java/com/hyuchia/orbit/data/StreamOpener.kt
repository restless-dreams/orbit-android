package com.hyuchia.orbit.data

/**
 * Opens documents through their streams, as Robolectric lets a test stand
 * in for the app that keeps one (`registerOutputStreamSupplier`): given up
 * or finished, the stream is closed.
 */
internal val StreamOpener = DocumentOpener { resolver, uri, mode ->
    resolver.openOutputStream(uri, mode)?.let { output -> OpenedDocument(output, finished = output::close, abandoned = output::close) }
}
