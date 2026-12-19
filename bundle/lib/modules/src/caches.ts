import {
    callNativeMethod,
    callNativeMethodSync,
} from '@valenced/modules/native'
import { debounce } from '@valenced/utils/callback'
import type { Metro } from '@valenced/modules/types'
import type { FilterResultFlag } from './finders/_internal'
import type { Filter } from './finders/filters'

const ExpectedCacheVersion = 3

export const Uncached: Cache = {
    blacklist: [],
    finds: {},
    version: ExpectedCacheVersion,
}

/**
 * Reserved finds key with the hash of the bundle the cache was built for.
 * Kept in finds, so the native cache format stays the same.
 */
const BundleKey = '$bundle'

// In-memory cache
export let cache: Cache = readCache() ?? Uncached

if (cache.version !== ExpectedCacheVersion) {
    Uncached.outdated = true
    cache = Uncached
}

function readCache() {
    try {
        return callNativeMethodSync('valenced.caches.modules.read', [])
    } catch (e) {
        // Throwing here aborts the host bundle. Running uncached is slower, but it boots.
        nativeLoggingHook(
            `\u001b[31mUnable to read modules cache: ${e}\u001b[0m`,
            2,
        )
        return null
    }
}

/**
 * Drops the cache when it was built for another bundle.
 *
 * Cached finds and blacklists are module IDs, which only fit the bundle they came from.
 * Native keys the cache file by app version and OTA commit, and that key can miss a bundle change.
 *
 * @param bundleHash The hash of the running bundle.
 */
export function validateCache(bundleHash: number) {
    if (cache !== Uncached) {
        if (cache.finds[BundleKey]?.[0] === bundleHash) return

        nativeLoggingHook(
            '\u001b[33mModules cache was built for another bundle, starting over\u001b[0m',
            1,
        )
        cache = Uncached
    }

    Uncached.finds[BundleKey] = { 0: bundleHash as FilterResultFlag }
}

export type Blacklist = Metro.ModuleID[]
export type Finds = Record<
    Filter['key'],
    Record<Metro.ModuleID, FilterResultFlag> | null
>

export interface Cache {
    blacklist: Blacklist
    finds: Finds
    version: number
    /** Indicates if the loader cache on an outdated format */
    outdated?: boolean
}

const save = debounce(() => {
    callNativeMethod('valenced.caches.modules.write', [
        cache.blacklist,
        cache.finds,
    ])
}, 1000)

export function cacheBlacklistedModule(id: Metro.ModuleID): boolean {
    cache.blacklist.push(id)
    save()

    return true
}

export function cacheFilterResultForId(
    key: keyof Finds,
    id: Metro.ModuleID,
    flag: FilterResultFlag,
): FilterResultFlag {
    const reg = (cache.finds[key] ??= {})
    reg[id] = flag

    save()

    return flag
}

export function cacheFilterNotFound(key: keyof Finds) {
    cache.finds[key] = null
}

export const getFilterMatches = (
    key: keyof Finds,
): Finds[keyof Finds] | undefined => cache.finds[key]

export const getBlacklistedModules = () => cache.blacklist

declare module '@valenced/modules/native' {
    interface NativeMethods {
        'valenced.caches.modules.read': [[], Cache | null]
        'valenced.caches.modules.write': [
            [blacklist: Blacklist, finds: Finds],
            void,
        ]
    }
}
