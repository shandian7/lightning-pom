// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DatabaseOutlined, PlusOutlined, SearchOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Select, Space, Table, Tag, Typography } from 'antd';
import { DEFAULT_PAGE_SIZE } from '../../api/api';
import { FailureAlert } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { BenchDrawer } from './knowledge/BenchDrawer';
import { ChunksDrawer } from './knowledge/ChunksDrawer';
import { DatasetModal } from './knowledge/DatasetModal';
import { DatasetsDrawer } from './knowledge/DatasetsDrawer';
import { ImportDrawer } from './knowledge/ImportDrawer';
import { useKnowledgeCard } from './knowledge/useKnowledgeCard';

/** The knowledge workspace: one dataset context, a document table, and drawers for import, bench and chunks. */
export function KnowledgeCard() {
  const kb = useKnowledgeCard();

  if (!kb.datasetsLoading && kb.activeDatasets.length === 0) {
    return (
      <Card size="small">
        <Empty description={t('kb.dataset.empty.body')}>
          {kb.canManage ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => kb.openDatasetModal()}>
              {t('kb.dataset.empty.cta')}
            </Button>
          ) : null}
        </Empty>
        <DatasetModal
          open={kb.datasetModal}
          editing={kb.editingDataset}
          form={kb.datasetForm}
          busy={kb.datasetBusy}
          onCancel={kb.closeDatasetModal}
          onFinish={(values) => void kb.saveDataset(values)}
        />
      </Card>
    );
  }

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      {kb.failure ? (
        <FailureAlert
          failure={kb.failure}
          onClose={kb.clearFailure}
          onRetry={() => void kb.loadDocuments(kb.current, kb.selected)}
          closable={false}
        />
      ) : null}

      <div
        style={{
          position: 'sticky',
          top: 0,
          zIndex: 2,
          background: 'var(--lp-bg)',
          paddingBlock: 'var(--lp-space-2)',
          display: 'flex',
          flexWrap: 'wrap',
          gap: 'var(--lp-space-2)',
          alignItems: 'center',
        }}
      >
        <Typography.Text type="secondary">{t('kb.context.dataset')}</Typography.Text>
        <Select
          aria-label={t('kb.context.dataset')}
          style={{ minWidth: 260 }}
          loading={kb.datasetsLoading}
          {...(kb.selected ? { value: kb.selected } : {})}
          onChange={kb.setSelected}
          options={kb.activeDatasets.map((dataset) => ({
            value: dataset.id,
            label: dataset.name,
          }))}
        />
        {kb.selectedDataset ? (
          <>
            <Tag>{t('kb.context.docs', { count: kb.page?.total ?? 0 })}</Tag>
            <Typography.Text type="secondary">
              {`TopK ${kb.selectedDataset.topK} · ${kb.selectedDataset.scoreThreshold.toFixed(2)}`}
            </Typography.Text>
          </>
        ) : null}
        {kb.canManage ? (
          <Button icon={<DatabaseOutlined />} onClick={kb.openDatasets}>
            {t('kb.context.manage')}
          </Button>
        ) : null}
        {kb.canManage ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={kb.openImport}>
            {t('kb.context.import')}
          </Button>
        ) : null}
        <Button icon={<SearchOutlined />} onClick={() => kb.setBenchOpen(true)}>
          {t('kb.context.bench')}
        </Button>
      </div>

      <Card size="small" title={t('kb.documents.title')}>
        <Table
          rowKey="id"
          size="small"
          loading={kb.loading}
          dataSource={kb.page?.records ?? []}
          columns={kb.documentColumns}
          rowClassName={(row) => (row.id === kb.highlighted ? 'lp-kb-row-flash' : '')}
          pagination={{
            current: kb.current,
            pageSize: DEFAULT_PAGE_SIZE,
            total: kb.page?.total ?? 0,
            onChange: (next) => void kb.loadDocuments(next, kb.selected),
          }}
          scroll={{ x: 760 }}
          locale={{ emptyText: <Empty description={t('kb.documents.empty')} /> }}
        />
      </Card>

      <ImportDrawer
        open={kb.importOpen}
        onClose={kb.closeImport}
        form={kb.importForm}
        datasets={kb.activeDatasets}
        selectedDataset={kb.selectedDataset}
        dragActive={kb.dragActive}
        onDragActiveChange={kb.setDragActive}
        file={kb.file}
        fileError={kb.fileError}
        reading={kb.reading}
        fileInputRef={kb.fileInputRef}
        onReadFile={(picked) => void kb.readFile(picked)}
        onDrop={kb.onDrop}
        onClearFile={kb.clearFile}
        onRemoveFile={kb.removeFile}
        text={kb.importText}
        estimatedChunks={kb.estimatedChunks}
        busy={kb.importBusy}
        onSubmit={(values) => void kb.ingest(values)}
      />

      <BenchDrawer
        open={kb.benchOpen}
        onClose={() => kb.setBenchOpen(false)}
        selectedDataset={kb.selectedDataset}
        query={kb.query}
        onQueryChange={kb.setQuery}
        topK={kb.topK}
        onTopKChange={kb.setTopK}
        searching={kb.searching}
        onRun={(sample) => void kb.runBench(sample)}
        hasResults={Object.keys(kb.results).length > 0}
        noDocuments={kb.page?.total === 0}
        canManage={kb.canManage}
        onOpenImport={kb.openImport}
        hits={kb.mergedHits}
        columns={kb.benchColumns}
      />

      <ChunksDrawer
        document={kb.chunksFor}
        onClose={kb.closeChunks}
        query={kb.chunkQuery}
        onQueryChange={kb.setChunkQuery}
        loading={kb.chunksLoading}
        chunks={kb.filteredChunks}
      />

      <DatasetsDrawer
        open={kb.datasetsOpen}
        onClose={kb.closeDatasets}
        datasets={kb.datasets}
        loading={kb.datasetsLoading}
        columns={kb.datasetColumns}
        onCreate={() => kb.openDatasetModal()}
      />

      <DatasetModal
        open={kb.datasetModal}
        editing={kb.editingDataset}
        form={kb.datasetForm}
        busy={kb.datasetBusy}
        onCancel={kb.closeDatasetModal}
        onFinish={(values) => void kb.saveDataset(values)}
      />
    </Space>
  );
}
