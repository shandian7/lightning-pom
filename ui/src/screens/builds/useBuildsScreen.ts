// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  createBuildRepository,
  deleteBuildRepository,
  isFailure,
  listBuildConfigs,
  listBuildRepositories,
  repositoryUrl,
  type BuildConfigView,
  type BuildRepositoryView,
  type Failure,
  type Page,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { scrollToTop } from '../../utils/scroll';
import { configColumns, repositoryColumns } from './columns';
import { repositoryWriteRequest, type RepositoryForm } from './RepositoryDrawer';

/** The builds console's two paged reads, write handlers, chart rows and column builders. */
export function useBuildsScreen(navigate: (path: string, replace?: boolean) => void) {
  const onReadFailure = useReport('build-list');
  const onWriteFailure = useReport('build-write');

  const [readFailures, setReadFailures] = useState<{
    configs?: Failure;
    repositories?: Failure;
  }>({});
  const [repositoryPage, setRepositoryPage] = useState<Page<BuildRepositoryView> | null>(null);
  const [configPage, setConfigPage] = useState<Page<BuildConfigView> | null>(null);
  const repositories = repositoryPage?.records ?? null;
  const configs = configPage?.records ?? null;
  const [repositoryPaging, setRepositoryPaging] = useState({
    pageNo: 1,
    pageSize: DEFAULT_PAGE_SIZE,
  });
  const [configPaging, setConfigPaging] = useState({ pageNo: 1, pageSize: DEFAULT_PAGE_SIZE });
  const [loading, setLoading] = useState(true);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [creatingConfig, setCreatingConfig] = useState(false);
  const [repositoryOpen, setRepositoryOpen] = useState(false);
  const [listEpoch, setListEpoch] = useState(0);

  const setRepositoryPageNo = useCallback(
    (pageNo: number) => setRepositoryPaging((current) => ({ ...current, pageNo })),
    [],
  );
  const setRepositoryPageSize = useCallback(
    (pageSize: number) => setRepositoryPaging((current) => ({ ...current, pageSize })),
    [],
  );
  const setConfigPageNo = useCallback(
    (pageNo: number) => setConfigPaging((current) => ({ ...current, pageNo })),
    [],
  );
  const setConfigPageSize = useCallback(
    (pageSize: number) => setConfigPaging((current) => ({ ...current, pageSize })),
    [],
  );

  const reload = useCallback(async () => {
    setLoading(true);
    const [repositoryAnswer, configAnswer] = await Promise.all([
      listBuildRepositories(repositoryPaging.pageNo, repositoryPaging.pageSize),
      listBuildConfigs(configPaging.pageNo, configPaging.pageSize),
    ]);
    const failures: { configs?: Failure; repositories?: Failure } = {};
    if (isFailure(repositoryAnswer)) {
      failures.repositories = repositoryAnswer;
    } else {
      setRepositoryPage(repositoryAnswer);
    }
    if (isFailure(configAnswer)) {
      failures.configs = configAnswer;
    } else {
      setConfigPage(configAnswer);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [onReadFailure, repositoryPaging, configPaging, listEpoch]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload);

  const listChanged = useCallback(() => {
    setListEpoch((value) => value + 1);
    void refresh();
  }, [refresh]);

  const onCreateRepository = useCallback(
    async (values: RepositoryForm) => {
      const request = repositoryWriteRequest(values);
      setBusy('repository');
      const answer = await createBuildRepository(request);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.repositories.created', { url: repositoryUrl(answer) }));
      setRepositoryOpen(false);
      setListEpoch((value) => value + 1);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const onDeleteRepository = useCallback(
    async (repository: BuildRepositoryView) => {
      setBusy(`repository:${repository.id}`);
      const answer = await deleteBuildRepository(repository.id);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.repositories.deleted', { url: repositoryUrl(repository) }));
      setListEpoch((value) => value + 1);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const repositoryById = useMemo(
    () => new Map((repositories ?? []).map((repository) => [repository.id, repository])),
    [repositories],
  );

  const repositoryColumnsFor = useMemo(
    () => repositoryColumns({ busy, onDelete: (row) => void onDeleteRepository(row) }),
    [busy, onDeleteRepository],
  );

  const configColumnsFor = useMemo(
    () =>
      configColumns({
        busy,
        repositoryById,
        onOpen: (config) => {
          navigate(`configs/${config.id}/runs`);
          scrollToTop();
        },
      }),
    [busy, navigate, repositoryById],
  );

  const configTypeRows = useMemo(() => {
    const counts = new Map<string, number>();
    for (const config of configs ?? []) {
      counts.set(config.type, (counts.get(config.type) ?? 0) + 1);
    }
    return [...counts.entries()].map(([name, value]) => ({ name, value }));
  }, [configs]);

  const repositoryKindRows = useMemo(() => {
    const counts = new Map<string, number>();
    for (const repository of repositories ?? []) {
      counts.set(repository.kind, (counts.get(repository.kind) ?? 0) + 1);
    }
    return [...counts.entries()].map(([name, value]) => ({ name, value }));
  }, [repositories]);

  return {
    readFailures,
    repositoryPage,
    configPage,
    repositories,
    configs,
    loading,
    notice,
    setNotice,
    busy,
    creatingConfig,
    setCreatingConfig,
    repositoryOpen,
    setRepositoryOpen,
    refresh,
    lastReadAt,
    stale,
    listChanged,
    onCreateRepository,
    onDeleteRepository,
    repositoryColumnsFor,
    configColumnsFor,
    configTypeRows,
    repositoryKindRows,
    setRepositoryPageNo,
    setRepositoryPageSize,
    setConfigPageNo,
    setConfigPageSize,
  };
}

export type BuildsScreenModel = ReturnType<typeof useBuildsScreen>;
