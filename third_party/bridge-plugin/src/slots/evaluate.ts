/**
 * Client bundle evaluation boundary.
 *
 * Executing untrusted client bundles inside `node:vm` is unsafe because Node's
 * `vm` module is not a security sandbox and untrusted JavaScript can escape to
 * the Host process or crash it. Bundle execution is therefore disabled
 * unconditionally; callers must use static extraction (`static-slots.ts` and
 * `bundle-locale.ts`) instead.
 */

import { createHash } from 'node:crypto'
import { isStubElement } from './react-stub.ts'

/** One captured slot registration, before the wire projection. */
export interface CapturedRegistration {
  readonly slot: string
  readonly id?: string
  readonly key?: string
  readonly order?: number
  readonly label?: string
  readonly priority?: number
  readonly locale?: string
  readonly component: unknown
  /** Component identity assigned at capture time. */
  readonly componentId: string
  readonly kind: 'component' | 'factory'
}

/** A component the evaluator captured and can render. */
export interface CapturedComponent {
  readonly componentId: string
  readonly component: unknown
  readonly slot: string
  readonly entryId: string
}

/** Result of evaluating one bundle. */
export interface EvaluatedBundle {
  readonly entryId: string
  readonly registrations: readonly CapturedRegistration[]
  /** Every slot name the bundle touched through `ctx.slots.inject`. */
  readonly injectedSlots: readonly string[]
  /** Module specifiers the bundle requested that could not be supplied. */
  readonly missingExternals: readonly string[]
  /** Non-fatal notes gathered while evaluating. */
  readonly warnings: readonly string[]
}

/** Failure raised when a bundle cannot be evaluated. */
export class BundleEvaluationError extends Error {
  /** The bundle that failed. */
  readonly entryId: string

  /**
   * @param entryId - the bundle that failed.
   * @param message - what went wrong.
   */
  constructor(entryId: string, message: string) {
    super(`client bundle ${entryId}: ${message}`)
    this.name = 'BundleEvaluationError'
    this.entryId = entryId
  }
}

/** Message reported when callers attempt to run untrusted JS bundles in a VM. */
export const VM_EXECUTION_DISABLED_MESSAGE =
  'VM bundle execution is disabled for security; use static extraction instead'

/**
 * Refuses to execute client bundle JavaScript inside `node:vm`.
 * @param entryId - the bundle's entry id (package name).
 * @param _source - ignored; untrusted JavaScript is never executed.
 * @throws {BundleEvaluationError} always, failing closed.
 */
export function evaluateBundleSource(entryId: string, _source: string): EvaluatedBundle {
  throw new BundleEvaluationError(entryId, VM_EXECUTION_DISABLED_MESSAGE)
}

/**
 * Refuses to read and execute a client bundle file inside `node:vm`.
 * @param entryId - the bundle's entry id.
 * @param _path - ignored; untrusted JavaScript is never executed.
 * @throws {BundleEvaluationError} always, failing closed.
 */
export async function evaluateBundleFile(entryId: string, _path: string): Promise<EvaluatedBundle> {
  throw new BundleEvaluationError(entryId, VM_EXECUTION_DISABLED_MESSAGE)
}

/** Digest of one bundle's source, recorded so a client can tell a redeploy from a rename. */
export function bundleDigest(source: string): string {
  return createHash('sha256').update(source).digest('hex')
}

/** Re-export so callers can type-check a rendered value without importing the stub module. */
export { isStubElement }
