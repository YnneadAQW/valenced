import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import './mocks/globals'

interface SavedCache {
    blacklist: number[]
    finds: Record<string, Record<number, number> | null>
    version: number
}

type Bundle = Record<number, [exports: unknown, deps?: number[]]>

const KeyX = 'valenced.props(x)'

// Module 1 has bad exports, module 2 exports x
const BundleA: Bundle = {
    0: [{ index: true }, [1, 2, 3]],
    1: [1],
    2: [{ x: 1 }, [1]],
    3: [{ y: 1 }],
}

// One more module at ID 1, so the IDs after it shift by one
const BundleB: Bundle = {
    0: [{ index: true }, [1, 2, 3, 4]],
    1: [{ z: 1 }],
    2: [1],
    3: [{ x: 1 }, [2]],
    4: [{ y: 1 }],
}

beforeEach(() => {
    vi.useFakeTimers()
})

afterEach(() => {
    vi.useRealTimers()
})

/**
 * Starts the runtime like a new process, with `saved` as the cache native returns.
 * Defines and requires every module of `bundle`.
 */
async function launch(saved: SavedCache | null | Error, bundle: Bundle) {
    vi.resetModules()

    const writes: [number[], SavedCache['finds']][] = []
    vi.doMock('@valenced/modules/native', () => ({
        callNativeMethodSync(name: string) {
            if (name !== 'valenced.caches.modules.read') return null
            if (saved instanceof Error) throw saved
            return structuredClone(saved)
        },
        async callNativeMethod(name: string, args: never) {
            if (name === 'valenced.caches.modules.write')
                writes.push(structuredClone(args))
            return null
        },
    }))
    vi.doMock('~constants', () => ({ FullVersion: 'test' }))

    const caches = await import('../src/caches')
    const { mBundleHash } = await import('../src/metro/patches')
    const { metroRequire } = await import('../src/metro/runtime')
    const { withProps } = await import('../src/finders/filters')
    const { lookupModule } = await import('../src/finders/lookup')

    expect(mBundleHash).toBeUndefined()

    for (const [id, [exports, deps]] of Object.entries(bundle))
        globalThis.__d(
            (_g, _r, _d, _a, module) => {
                module.exports = exports
            },
            Number(id),
            deps ?? [],
        )
    for (const id of Object.keys(bundle)) metroRequire(Number(id))

    return {
        caches,
        find: (prop: string) => lookupModule(withProps(prop))[1],
        /** The cache as native has it after the pending save. */
        saved(): SavedCache {
            vi.advanceTimersByTime(1000)
            const [blacklist, finds] = writes.at(-1)!
            return { blacklist, finds, version: 3 }
        },
    }
}

test('keeps the cache when the bundle is the same', async () => {
    const first = await launch(null, BundleA)
    expect(first.caches.cache).toBe(first.caches.Uncached)
    expect(first.find('x')).toBe(2)

    const saved = first.saved()
    expect(saved.blacklist).toEqual([1])
    expect(saved.finds[KeyX]).toEqual({ 2: 3 })

    const second = await launch(saved, BundleA)
    expect(second.caches.cache).not.toBe(second.caches.Uncached)
    expect(second.caches.getBlacklistedModules()).toEqual([1])
    expect(second.caches.getFilterMatches(KeyX)).toEqual({ 2: 3 })
    expect(second.find('x')).toBe(2)
})

test('drops the cache when the bundle changed', async () => {
    const saved = (await launch(null, BundleA)).saved()

    const next = await launch(saved, BundleB)
    expect(next.caches.cache).toBe(next.caches.Uncached)
    // Module 1 was blacklisted, and module 2 matched x
    expect(next.find('z')).toBe(1)
    expect(next.find('x')).toBe(3)

    // Saved for the new bundle, so the launch after it keeps the cache
    const after = await launch(next.saved(), BundleB)
    expect(after.caches.cache).not.toBe(after.caches.Uncached)
    expect(after.caches.getBlacklistedModules()).toEqual([2])
    expect(after.find('x')).toBe(3)
})

test('drops the cache when a dependency map changed', async () => {
    const saved = (await launch(null, BundleA)).saved()

    const next = await launch(saved, { ...BundleA, 0: [{}, [3, 2, 1]] })
    expect(next.caches.cache).toBe(next.caches.Uncached)
})

test('drops the cache when any module depends on another ID', async () => {
    // 40 modules that each depend on the one before
    const chain: Bundle = {}
    for (let id = 0; id < 40; id++) chain[id] = [{}, id ? [id - 1] : []]

    for (let id = 2; id < 40; id++) {
        const saved = (await launch(null, chain)).saved()
        const next = await launch(saved, { ...chain, [id]: [{}, [id - 2]] })
        expect(next.caches.cache, `module ${id}`).toBe(next.caches.Uncached)
    }
})

test('hashes the same bundle the same way on every launch', async () => {
    const hashes = new Set<number | undefined>()
    for (let i = 0; i < 3; i++)
        hashes.add((await launch(null, BundleB)).saved().finds.$bundle?.[0])

    expect([...hashes]).toEqual([expect.any(Number)])
})

test('drops a cache saved without a bundle hash', async () => {
    const next = await launch(
        { blacklist: [1], finds: { [KeyX]: { 2: 3 } }, version: 3 },
        BundleB,
    )
    expect(next.caches.cache).toBe(next.caches.Uncached)
    expect(next.find('x')).toBe(3)
})

test('runs uncached when native cannot read the cache', async () => {
    const next = await launch(new Error('not registered'), BundleA)
    expect(next.caches.cache).toBe(next.caches.Uncached)
    expect(next.find('x')).toBe(2)
})
