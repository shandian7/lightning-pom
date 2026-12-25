// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined } from '@ant-design/icons';
import { Button, Card, Flex, Space, Spin, Tabs, Tag, Typography } from 'antd';
import { useEffect, useRef, useState } from 'react';
import { isScriptFailure, readScript, type Failure, type ScriptView } from '../../api/api';
import { when } from '../../utils/time';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t, type MessageKey } from '../../i18n/i18n';
import { RunPanel } from './RunPanel';
import { ScriptContent } from './ScriptContent';
import { ScriptHistory } from './ScriptHistory';
import { TriggersPanel } from './TriggersPanel';

export const SCRIPT_SECTIONS = ['content', 'run', 'history', 'triggers'] as const;
export type ScriptSection = (typeof SCRIPT_SECTIONS)[number];

export function scriptSectionOf(value: string | undefined): ScriptSection {
  return (SCRIPT_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as ScriptSection)
    : 'content';
}

/**
 * One script as its own page. The library used to carry the body, the run form, the history table and the
 * trigger drawer as row buttons and overlays; the tab bar is the split between what the script says and the
 * three things an operator does with it. The section is a hash segment (`#/scripts/<id>/history`), so a
 * hand-over link opens the same tab.
 */
export function ScriptDetail(props: {
  scriptId: string;
  initialScript: ScriptView | null;
  section: ScriptSection;
  autoOpenRunId?: string | null;
  onOpenRun?: (runId: string) => void;
  onCloseRun?: () => void;
  onSection: (next: ScriptSection) => void;
  onBack: () => void;
  onListChanged: () => void;
}) {
  const onRead = useReport('script-detail');
  const [script, setScript] = useState<ScriptView | null>(() =>
    props.initialScript !== null && props.initialScript.id === props.scriptId
      ? props.initialScript
      : null,
  );
  const [loading, setLoading] = useState(script === null);
  const [readFailures, setReadFailures] = useState<{ script?: Failure }>({});
  const [readEpoch, setReadEpoch] = useState(0);
  const attempted = useRef<string | null>(null);

  // The list already holds the row when the operator clicked it. A direct link has no row, so it reads the
  // one script; either way an updated list can hand a newer copy of the same script.
  useEffect(() => {
    if (props.initialScript !== null && props.initialScript.id === props.scriptId) {
      setScript(props.initialScript);
      setLoading(false);
    }
  }, [props.scriptId, props.initialScript]);

  useEffect(() => {
    if (script !== null && script.id === props.scriptId) {
      setLoading(false);
      return;
    }
    // One read per id. A failed read is an answer too; without this guard the null it leaves behind is a
    // dependency change that would ask the same unreadable id again forever.
    if (attempted.current === props.scriptId) {
      return;
    }
    attempted.current = props.scriptId;
    let live = true;
    setLoading(true);
    void readScript(props.scriptId).then((answer) => {
      if (!live) {
        return;
      }
      setLoading(false);
      if (isScriptFailure(answer)) {
        setReadFailures({ script: answer });
        // The page keeps the refusal beside its own card; only a shell decision goes further.
        onRead(escalatedFailure([answer]));
        setScript(null);
        return;
      }
      setReadFailures({});
      onRead(null);
      setScript(answer);
    });
    return () => {
      live = false;
    };
  }, [script, onRead, props.scriptId, readEpoch]);

  // The retry is the same read asked again, so the one-per-id guard is what it has to lift first.
  const retryRead = () => {
    attempted.current = null;
    setReadEpoch((value) => value + 1);
  };

  return (
    <>
      <div className="lp-detail-head">
        <Button
          type="text"
          className="lp-detail-back"
          icon={<ArrowLeftOutlined />}
          onClick={props.onBack}
        >
          {t('scripts.detail.back')}
        </Button>
        {script !== null ? (
          <Flex vertical gap={4}>
            <Typography.Title level={2} className="lp-detail-title">
              {script.name}
            </Typography.Title>
            <Space size={10} wrap className="lp-detail-meta">
              <Tag>{t(`scripts.kind.${script.kind}` as MessageKey)}</Tag>
              <Typography.Text type="secondary">
                {t('scripts.updatedAt')}: {when(script.updatedAtEpochMillis)}
              </Typography.Text>
              <Typography.Text type="secondary">
                {t('scripts.updatedBy')}: {script.updatedBy}
              </Typography.Text>
            </Space>
          </Flex>
        ) : null}
      </div>

      <InlineFailures failures={[readFailures.script]} onRetry={retryRead} />

      {loading ? (
        <Card>
          <Spin description={t('scripts.loading')} />
        </Card>
      ) : script === null ? (
        <Card>
          <Typography.Text type="secondary">{t('scripts.detail.unread')}</Typography.Text>
        </Card>
      ) : (
        <Tabs
          className="lp-page-tabs"
          activeKey={props.section}
          onChange={(key) => props.onSection(scriptSectionOf(key))}
          destroyOnHidden
          items={[
            {
              key: 'content',
              label: t('scripts.section.content'),
              children: (
                <ScriptContent
                  script={script}
                  onUpdated={setScript}
                  onDeleted={() => {
                    props.onListChanged();
                    props.onBack();
                  }}
                />
              ),
            },
            {
              key: 'run',
              label: t('scripts.section.run'),
              children: <RunPanel script={script} onRan={props.onListChanged} />,
            },
            {
              key: 'history',
              label: t('scripts.section.history'),
              children: (
                <ScriptHistory
                  script={script}
                  autoOpenRunId={props.autoOpenRunId}
                  onOpenRun={props.onOpenRun}
                  onCloseRun={props.onCloseRun}
                />
              ),
            },
            {
              key: 'triggers',
              label: t('scripts.section.triggers'),
              children: <TriggersPanel script={script} />,
            },
          ]}
        />
      )}
    </>
  );
}
