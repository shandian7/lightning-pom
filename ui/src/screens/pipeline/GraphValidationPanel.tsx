// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Typography } from 'antd';
import { t } from '../../i18n/i18n';
import { scrollElementIntoView } from '../../utils/scroll';
import type { GraphValidationIssue } from './graphModel';

export function GraphValidationPanel(props: {
  issues: GraphValidationIssue[];
  onSelectStage: (stageKey: string) => void;
}) {
  return (
    <div className="pipeline-validation" aria-live="polite">
      <strong>{t('pipelines.graph.validation')}</strong>
      {props.issues.length === 0 ? (
        <Typography.Text type="success">{t('pipelines.graph.valid')}</Typography.Text>
      ) : null}
      {props.issues.map((issue) => {
        const key = `${issue.level}:${issue.stageKey ?? ''}:${issue.message}`;
        if (issue.stageKey !== undefined) {
          // Every validation answer has a non-pointer way to reach the fix: the message itself
          // selects the offending stage so its card and dependency form come into view.
          return (
            <Button
              key={key}
              type="link"
              danger={issue.level === 'error'}
              onClick={() => {
                const stageKey = issue.stageKey as string;
                props.onSelectStage(stageKey);
                // Selection expands the stage card below the graph. Wait one frame for that render,
                // then move keyboard focus to its stage-key field instead of only scrolling it into
                // view and leaving the operator in the validation list.
                requestAnimationFrame(() => {
                  const card = document.querySelector<HTMLElement>(
                    `[data-stage-editor-key="${CSS.escape(stageKey)}"]`,
                  );
                  scrollElementIntoView(card, { block: 'center', behavior: 'smooth' });
                  card
                    ?.querySelector<HTMLElement>('input[aria-label]')
                    ?.focus({ preventScroll: true });
                });
              }}
            >
              {t(issue.message, issue.params)}
            </Button>
          );
        }
        return (
          <Alert
            key={key}
            type={issue.level === 'error' ? 'error' : 'warning'}
            showIcon
            title={t(issue.message, issue.params)}
          />
        );
      })}
    </div>
  );
}
