// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import type { Failure } from '../api/api';
import { resolve, t, type Sentence } from '../i18n/i18n';
import { scrollElementIntoView } from '../utils/scroll';
import { guidanceFor } from './failureGuidance';

/**
 * A named answer slot per read. `report('ops')` hands back the one callback that owns that slot, and it is the
 * same callback every render - a screen reloads when the callback it is handed changes, so an unstable factory
 * here would put every card into a fetch loop.
 */
export type Reporter = (owner: string) => (answer: Failure | null) => void;

/**
 * One place where a Failure becomes something an operator can read. A sentence that arrived from elsewhere is
 * shown as it came and never parsed; one of ours is resolved here at render time, which is what lets an alert
 * already on screen follow a language switch instead of staying in the language the request failed in.
 *
 * The machine code is metadata, not a sentence: it is what an operator reads out to whoever is asked about the
 * failure, and it is the only part of this alert that is the same in every language. It stays visible and
 * copyable; the contract's raw English is folded into "technical details" so a localized sentence leads even
 * when the control plane supplied its own wording.
 *
 * The scroll is not decoration: this alert renders above the fold on the machine screen, where the forms that
 * fail are at the bottom of a long page. An error nobody sees is an error that did not happen. But an operator
 * who is already reading the top of the screen - the previous alert still up - is not served by being yanked
 * off a long table mid-read, so the jump only happens when the fresh alert lands outside the viewport.
 */
export function FailureAlert(props: {
  failure: Failure;
  onClose: () => void;
  /** Inline retry for a section-level read; the global alert region leaves this unset. */
  onRetry?: () => void;
  /** Persistent failures keep the notice in place and omit the close affordance. */
  closable?: boolean;
  /** A short local label such as "配置问题", rendered beside the lead sentence. */
  tag?: Sentence;
  /** An actionable sentence under the lead, kept separate from the contract's raw words. */
  hint?: Sentence;
  /** What remains usable while this failure is on screen. */
  scope?: Sentence;
  /** Bottom spacing; inline stacks pass zero and own their gap. */
  marginBottom?: number;
  /** Focus the alert itself after a local write failure inside a portal, so keyboard users reach it. */
  focusOnFailure?: boolean;
}) {
  const { failure, focusOnFailure = false } = props;
  const focusOnFailureRef = useRef(focusOnFailure);
  focusOnFailureRef.current = focusOnFailure;
  const alertRef = useRef<HTMLDivElement>(null);
  const copiedTimer = useRef<number | null>(null);
  const [copied, setCopied] = useState(false);
  // The failure object is the trigger, not an input: a new failure has to scroll again, and the effect body
  // reads nothing else. Biome's "unnecessary dependency" half is off in biome.json for exactly this shape.
  // `scrollElementIntoView` defaults to `block: 'nearest'`, so the alert itself comes into view with the
  // smallest scroll that can do it; the shared helper also owns the reduced-motion decision.
  useEffect(() => {
    const alert = alertRef.current;
    if (alert !== null) {
      if (focusOnFailureRef.current) {
        alert.focus({ preventScroll: true });
      }
      const rect = alert.getBoundingClientRect();
      if (rect.bottom >= 0 && rect.top <= window.innerHeight) {
        return;
      }
      scrollElementIntoView(alert);
    }
  }, [failure]);
  useEffect(
    () => () => {
      if (copiedTimer.current !== null) {
        window.clearTimeout(copiedTimer.current);
      }
    },
    [],
  );
  const copyCode = useCallback(async () => {
    if (failure.code === null || navigator.clipboard === undefined) {
      return;
    }
    try {
      await navigator.clipboard.writeText(failure.code);
      setCopied(true);
      copiedTimer.current = window.setTimeout(() => setCopied(false), 1600);
    } catch {
      // The code stays visible; copying is a convenience, not the only way to report it.
    }
  }, [failure.code]);
  const tone = failure.kind === 'unreachable' || failure.kind === 'agent' ? 'warning' : 'error';
  // The operator's own sentence (detail) leads; the contract's sentence drops to a quiet second line when
  // both exist. With no detail of ours, the contract's words are the only line. Raw contract text is the one
  // case that belongs behind a disclosure: it is evidence, not the operator's instruction.
  const lead = failure.detail ? resolve(failure.detail) : resolve(failure.message);
  const technical =
    failure.detail !== undefined && 'text' in failure.message ? resolve(failure.message) : null;
  const secondary =
    failure.detail !== undefined && technical === null ? resolve(failure.message) : null;
  const help = guidanceFor(failure.code);
  const tag = props.tag ?? help?.tag;
  const hint = props.hint ?? help?.hint;
  const scope = props.scope ?? help?.scope;
  const hasBody =
    secondary !== null ||
    hint !== undefined ||
    technical !== null ||
    props.onRetry !== undefined ||
    scope !== undefined;
  return (
    <div
      ref={alertRef}
      tabIndex={props.focusOnFailure === true ? -1 : undefined}
      role={props.focusOnFailure === true ? 'alert' : undefined}
      style={{ width: '100%' }}
    >
      <Alert
        className={`lp-failure lp-failure--${tone}`}
        type={tone}
        showIcon
        closable={props.closable ?? true}
        title={
          <>
            <span className="lp-failure-lead">{lead}</span>
            {tag !== undefined ? <span className="lp-failure-tag">{resolve(tag)}</span> : null}
            {failure.code !== null ? (
              <span className="lp-failure-code">
                <code>{failure.code}</code>
                <button
                  type="button"
                  className="lp-failure-copy"
                  onClick={() => void copyCode()}
                  aria-label={t('failure.copyCode')}
                >
                  {copied ? t('failure.copied') : t('failure.copyCode')}
                </button>
              </span>
            ) : null}
          </>
        }
        description={
          hasBody ? (
            <div className="lp-failure-body">
              {secondary !== null ? <div className="lp-failure-secondary">{secondary}</div> : null}
              {hint !== undefined ? <div className="lp-failure-hint">{resolve(hint)}</div> : null}
              {technical !== null ? (
                <details className="lp-failure-tech">
                  <summary>{t('failure.technicalDetails')}</summary>
                  <code>{technical}</code>
                </details>
              ) : null}
              {props.onRetry !== undefined || scope !== undefined ? (
                <div className="lp-failure-actions">
                  {props.onRetry !== undefined ? (
                    <Button size="small" onClick={props.onRetry}>
                      {t('failure.retry')}
                    </Button>
                  ) : null}
                  {scope !== undefined ? (
                    <span className="lp-failure-scope">{resolve(scope)}</span>
                  ) : null}
                </div>
              ) : null}
            </div>
          ) : undefined
        }
        style={{ marginBottom: props.marginBottom ?? 16 }}
        onClose={props.onClose}
      />
    </div>
  );
}
