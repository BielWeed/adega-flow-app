package com.barberflow.app

internal enum class EntryRoute { LOADING, LOGIN, WORKSPACE }
internal fun entryRoute(initialized: Boolean, signedIn: Boolean, localAccess: Boolean): EntryRoute = when {
    !initialized -> EntryRoute.LOADING
    signedIn || localAccess -> EntryRoute.WORKSPACE
    else -> EntryRoute.LOGIN
}
