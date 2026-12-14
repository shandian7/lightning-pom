import {
  ArrowDownOutlined,
  ArrowUpOutlined,
  DeleteOutlined,
  EditOutlined,
  PlusOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Checkbox,
  Flex,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Segmented,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  checkAiProvider,
  createAiModel,
  createAiProvider,
  deleteAiCredential,
  deleteAiModel,
  deleteAiProvider,
  isFailure,
  listAiModels,
  listAiProviders,
  putAiCredential,
  putAiPreference,
  sortAiModels,
  sortAiProviders,
  updateAiModel,
  updateAiProvider,
  type AiCheckView,
  type AiModelBody,
  type AiModelType,
  type AiModelView,
  type AiProviderBody,
  type AiProviderView,
  type Failure,
  type Page,
  unreachableFailure,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import type { InputRef } from 'antd/es/input';
import {
  PROVIDER_PRESETS,
  modelPresets,
  providerNameKey,
  providerPreset,
  type ModelPreset,
} from './presets';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

const MODEL_TYPES: AiModelType[] = ['CHAT', 'EMBEDDING'];

type ProviderForm = {
  presetCode: string;
  providerCode: string;
  name: string;
  logoKey?: string | null;
  baseUrl: string;
  capabilities: AiModelType[];
  sortOrder?: number;
  enabled?: boolean;
};

/** The identity fields exactly as the dialog edits them; extra view columns are ignored. */
function providerFormValues(provider: AiProviderView): ProviderForm {
  return {
    presetCode: '',
    providerCode: provider.providerCode,
    name: provider.name,
    logoKey: provider.logoKey ?? '',
    baseUrl: provider.baseUrl,
    capabilities: provider.capabilities.filter(
      (capability): capability is AiModelType =>
        capability === 'CHAT' || capability === 'EMBEDDING',
    ),
    sortOrder: provider.sortOrder,
    enabled: provider.enabled,
  };
}

function newProviderValues(sortCount: number): ProviderForm {
  return {
    presetCode: '',
    providerCode: '',
    name: '',
    logoKey: '',
    baseUrl: '',
    capabilities: ['CHAT'],
    sortOrder: sortCount,
    enabled: true,
  };
}

type ModelForm = {
  providerId: string;
  modelType: AiModelType;
  modelName: string;
  displayName: string;
  sortOrder?: number;
  enabled?: boolean;
  toolCalling?: boolean;
};

function modelFormValues(model: AiModelView): ModelForm {
  return {
    providerId: model.providerId,
    modelType: model.modelType,
    modelName: model.modelName,
    displayName: model.displayName,
    sortOrder: model.sortOrder,
    enabled: model.enabled,
    toolCalling: model.extData?.toolCalling === true,
  };
}

function providerBody(values: ProviderForm): AiProviderBody {
  return {
    providerCode: values.providerCode.trim(),
    name: values.name.trim(),
    logoKey: values.logoKey?.trim() || null,
    baseUrl: values.baseUrl.trim(),
    capabilities: values.capabilities,
    sortOrder: values.sortOrder ?? 0,
    enabled: values.enabled ?? true,
  };
}

function modelBody(values: ModelForm, existing?: AiModelView): AiModelBody {
  return {
    providerId: values.providerId,
    modelType: values.modelType,
    modelName: values.modelName.trim(),
    displayName: values.displayName.trim(),
    sortOrder: values.sortOrder ?? 0,
    enabled: values.enabled ?? true,
    ...(existing === undefined ? { defaultParams: {} } : { defaultParams: existing.defaultParams }),
    extData: { ...(existing?.extData ?? {}), toolCalling: values.toolCalling === true },
  };
}

export function AiModels(props: {
  report: Reporter;
  platformAdmin: boolean;
  canManageTenantModels: boolean;
  onChanged: () => Promise<void>;
}) {
  const reportRef = useRef(props.report);
  reportRef.current = props.report;
  const onReadFailure = useCallback(
    (failure: Failure | null) => reportRef.current('ai-models-read')(failure),
    [],
  );
  const onWriteFailure = useCallback(
    (failure: Failure | null) => reportRef.current('ai-models-write')(failure),
    [],
  );
  const [providers, setProviders] = useState<AiProviderView[]>([]);
  const [models, setModels] = useState<AiModelView[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  const [loading, setLoading] = useState(true);
  const [readFailure, setReadFailure] = useReadFailure();
  const [writeFailure, setWriteFailure] = useState<Failure | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [credentialKey, setCredentialKey] = useState('');
  const [check, setCheck] = useState<AiCheckView | null>(null);
  const [providerEditor, setProviderEditor] = useState<AiProviderView | null | undefined>(
    undefined,
  );
  const [modelEditor, setModelEditor] = useState<AiModelView | null | undefined>(undefined);
  const [modalError, setModalError] = useState<Failure | null>(null);
  // The candidate a create dialog was opened for; consumed once by the form's initial values.
  const [modelSeed, setModelSeed] = useState<ModelPreset | undefined>(undefined);
  const [modelTypeFilter, setModelTypeFilter] = useState<AiModelType | null>(null);
  const [providerForm] = Form.useForm<ProviderForm>();
  const [modelForm] = Form.useForm<ModelForm>();
  // The preset picker only drives the create dialog; editing keeps the stored row untouched.
  const presetChoice = Form.useWatch('presetCode', providerForm);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  // Chrome re-injects a learned value (the signed-in account) into this field *after* mount,
  // later than React's first paint - and `autoComplete="off"` alone does not stop it on a page
  // Chrome once classified as a login surface. One forced clear after mount removes it; the
  // field's own name/off attributes keep it out of future learning.
  const providerSearchRef = useRef<InputRef>(null);
  // The filter is read-only until focused: no autofill manager writes into a read-only field,
  // and the value unlocks the moment the user clicks or tabs to it.
  const [searchEditable, setSearchEditable] = useState(false);
  useLayoutEffect(() => {
    const input = providerSearchRef.current?.input as HTMLInputElement | undefined;
    if (input !== undefined && input.value !== '') {
      input.value = '';
    }
  }, []);

  const reload = useCallback(async () => {
    setLoading(true);
    const [providerAnswer, modelAnswer] = await Promise.all([listAiProviders(), listAiModels()]);
    const failures = [providerAnswer, modelAnswer].filter(isFailure);
    if (failures.length > 0) {
      const failure = failures[0] as Failure;
      setReadFailure(failure);
      onReadFailure(escalatedFailure(failures));
    } else {
      const nextProviders = providerAnswer as AiProviderView[];
      const nextModels = modelAnswer as AiModelView[];
      setProviders(nextProviders);
      setModels(nextModels);
      setReadFailure(null);
      onReadFailure(null);
      setSelectedId((current) =>
        current !== null && nextProviders.some((provider) => provider.id === current)
          ? current
          : (sortedProviders(nextProviders)[0]?.id ?? null),
      );
    }
    setLoading(false);
  }, [onReadFailure, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const sorted = useMemo(() => sortedProviders(providers), [providers]);
  const filteredProviders = useMemo(() => {
    const needle = search.trim().toLowerCase();
    if (needle === '') {
      return sorted;
    }
    return sorted.filter((provider) =>
      `${provider.name} ${provider.providerCode} ${provider.baseUrl}`
        .toLowerCase()
        .includes(needle),
    );
  }, [search, sorted]);
  const selected = sorted.find((provider) => provider.id === selectedId) ?? null;
  const providerModels = useMemo(
    () =>
      models
        .filter((model) => model.providerId === selectedId)
        .sort((a, b) => a.sortOrder - b.sortOrder || a.displayName.localeCompare(b.displayName)),
    [models, selectedId],
  );
  // The preset catalogue for the selected provider, minus what is already filed. Empty for custom
  // providers and for Ollama-style local endpoints, whose models are only known after they run.
  const configuredNames = useMemo(
    () => new Set(providerModels.map((model) => model.modelName)),
    [providerModels],
  );
  const candidatePresets = useMemo(() => {
    if (!props.platformAdmin || selected === null) {
      return [];
    }
    return modelPresets(selected.providerCode).filter(
      (preset) =>
        !configuredNames.has(preset.modelName) &&
        (modelTypeFilter === null || preset.modelType === modelTypeFilter),
    );
  }, [props.platformAdmin, selected, configuredNames, modelTypeFilter]);

  useEffect(() => {
    setPageNo(1);
    setCheck(null);
    setCredentialKey('');
  }, [selectedId]);

  const page = useMemo<Page<AiModelView>>(() => {
    const pages = Math.max(1, Math.ceil(providerModels.length / pageSize));
    const current = Math.min(pageNo, pages);
    return {
      records: providerModels.slice((current - 1) * pageSize, current * pageSize),
      total: providerModels.length,
      size: pageSize,
      current,
      pages: providerModels.length === 0 ? 0 : pages,
    };
  }, [pageNo, pageSize, providerModels]);

  const runWrite = useCallback(
    async (
      key: string,
      action: () => Promise<unknown | Failure>,
      onFailure?: (failure: Failure) => void,
    ) => {
      setBusy(key);
      setWriteFailure(null);
      // A rejected write call is the same fact as an unanswered fetch: it must surface as a
      // sentence in the dialog it was started from, never as an unhandled rejection.
      const answer = await action().catch((error: unknown) => unreachableFailure(error));
      setBusy(null);
      if (isFailure(answer)) {
        setWriteFailure(answer);
        onFailure?.(answer);
        onWriteFailure(answer);
        return false;
      }
      onWriteFailure(null);
      setNotice(t('ai.models.saved'));
      await reload();
      await props.onChanged();
      return true;
    },
    [onWriteFailure, props.onChanged, reload],
  );

  const moveProvider = async (provider: AiProviderView, delta: -1 | 1) => {
    const index = sorted.findIndex((item) => item.id === provider.id);
    const target = index + delta;
    if (index < 0 || target < 0 || target >= sorted.length) {
      return;
    }
    const ids = sorted.map((item) => item.id);
    const a = ids[index] as string;
    const b = ids[target] as string;
    ids[index] = b;
    ids[target] = a;
    await runWrite(`provider-order:${provider.id}`, () => sortAiProviders(ids));
  };

  const moveModel = useCallback(
    async (model: AiModelView, delta: -1 | 1) => {
      const index = providerModels.findIndex((item) => item.id === model.id);
      const target = index + delta;
      if (index < 0 || target < 0 || target >= providerModels.length) {
        return;
      }
      const ids = providerModels.map((item) => item.id);
      const a = ids[index] as string;
      const b = ids[target] as string;
      ids[index] = b;
      ids[target] = a;
      await runWrite(`model-order:${model.id}`, () => sortAiModels(model.providerId, ids));
    },
    [providerModels, runWrite],
  );

  const toggleProvider = async (provider: AiProviderView, enabled: boolean) => {
    await runWrite(`provider-enabled:${provider.id}`, () =>
      updateAiProvider(provider.id, {
        providerCode: provider.providerCode,
        name: provider.name,
        logoKey: provider.logoKey,
        baseUrl: provider.baseUrl,
        capabilities: provider.capabilities,
        sortOrder: provider.sortOrder,
        enabled,
      }),
    );
  };

  const togglePlatformModel = useCallback(
    async (model: AiModelView, enabled: boolean) => {
      await runWrite(`model-enabled:${model.id}`, () =>
        updateAiModel(model.id, {
          providerId: model.providerId,
          modelType: model.modelType,
          modelName: model.modelName,
          displayName: model.displayName,
          defaultParams: model.defaultParams,
          extData: model.extData,
          sortOrder: model.sortOrder,
          enabled,
        }),
      );
    },
    [runWrite],
  );

  const changePreference = useCallback(
    async (model: AiModelView, patch: { enabled?: boolean; isDefault?: boolean }) => {
      await runWrite(`preference:${model.id}`, () => putAiPreference(model.id, patch));
    },
    [runWrite],
  );

  const saveCredential = async () => {
    if (selected === null) {
      return;
    }
    if (credentialKey.trim() === '') {
      if (selected.hasCredential) {
        setNotice(t('ai.models.apiKeyUnchanged'));
        return;
      }
      setWriteFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'ai.models.apiKeyNeed' },
      });
      return;
    }
    const saved = await runWrite(`credential:${selected.id}`, () =>
      putAiCredential(selected.id, credentialKey),
    );
    if (saved) {
      setCredentialKey('');
    }
  };

  const testCredential = async () => {
    if (selected === null) {
      return;
    }
    setBusy('check');
    setWriteFailure(null);
    const answer = await checkAiProvider(
      selected.id,
      credentialKey.trim() === '' ? undefined : credentialKey,
    );
    setBusy(null);
    if (isFailure(answer)) {
      setWriteFailure(answer);
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    setCheck(answer);
  };

  const openProvider = (provider: AiProviderView | null) => {
    setProviderEditor(provider);
    setModalError(null);
  };

  /** A preset fills the identity fields; everything it filled stays editable before saving. */
  const applyPreset = (code: string | undefined) => {
    const preset = code ? providerPreset(code) : null;
    if (preset === null) {
      providerForm.setFieldsValue({ presetCode: code ?? '' });
      return;
    }
    const nameKey = providerNameKey(preset.code);
    providerForm.setFieldsValue({
      presetCode: preset.code,
      providerCode: preset.code,
      name: nameKey === null ? preset.code : t(nameKey),
      baseUrl: preset.baseUrl,
      capabilities: preset.capabilities,
    });
  };

  const submitProvider = async () => {
    const values = await providerForm.validateFields();
    if (providerEditor === undefined) {
      return;
    }
    const body = providerBody(values);
    const editing = providerEditor;
    const ok = await runWrite(
      'provider-save',
      () => (editing === null ? createAiProvider(body) : updateAiProvider(editing.id, body)),
      setModalError,
    );
    if (ok) {
      setProviderEditor(undefined);
    }
  };

  const openModel = useCallback((model: AiModelView | null, preset?: ModelPreset) => {
    setModelEditor(model);
    setModelSeed(preset);
    setModalError(null);
  }, []);

  const submitModel = async () => {
    if (selected === null) {
      return;
    }
    const values = await modelForm.validateFields();
    if (modelEditor === undefined) {
      return;
    }
    const editing = modelEditor;
    const body = modelBody(values, editing ?? undefined);
    const ok = await runWrite(
      'model-save',
      () => (editing === null ? createAiModel(body) : updateAiModel(editing.id, body)),
      setModalError,
    );
    if (ok) {
      setModelEditor(undefined);
    }
  };

  const columns: TableProps<AiModelView>['columns'] = useMemo(
    () => [
      {
        title: t('ai.models.displayName'),
        dataIndex: 'displayName',
        key: 'displayName',
        render: (value: string, row: AiModelView) => (
          <Space size={6} wrap>
            <span>{value}</span>
            {row.isDefault ? <Tag color="green">{t('ai.models.default')}</Tag> : null}
            {!row.usable ? <Tag>{t('ai.models.unusable')}</Tag> : null}
          </Space>
        ),
      },
      { title: t('ai.models.modelName'), dataIndex: 'modelName', key: 'modelName' },
      {
        title: t('ai.models.modelType'),
        dataIndex: 'modelType',
        key: 'modelType',
        render: (value: AiModelType) => t(`ai.models.type.${value}`),
      },
      {
        title: t('ai.models.platformEnabled'),
        key: 'enabled',
        render: (_, row: AiModelView) =>
          props.platformAdmin ? (
            <Switch
              aria-label={`${t('ai.models.platformEnabled')}: ${row.displayName}`}
              checked={row.enabled}
              loading={busy === `model-enabled:${row.id}`}
              onChange={(checked) => void togglePlatformModel(row, checked)}
            />
          ) : (
            t(row.enabled ? 'ai.models.enabled' : 'ai.models.disabled')
          ),
      },
      {
        title: t('ai.models.tenantEnabled'),
        key: 'tenantEnabled',
        render: (_, row: AiModelView) =>
          props.canManageTenantModels ? (
            <Switch
              aria-label={`${t('ai.models.tenantEnabled')}: ${row.displayName}`}
              checked={row.tenantEnabled}
              loading={busy === `preference:${row.id}`}
              onChange={(checked) => void changePreference(row, { enabled: checked })}
            />
          ) : (
            t(row.tenantEnabled ? 'ai.models.enabled' : 'ai.models.disabled')
          ),
      },
      {
        title: t('ai.models.default'),
        key: 'isDefault',
        render: (_, row: AiModelView) =>
          props.canManageTenantModels ? (
            <Button
              size="small"
              disabled={row.isDefault || busy === `preference:${row.id}`}
              onClick={() => void changePreference(row, { isDefault: true })}
            >
              {row.isDefault ? t('ai.models.default') : t('ai.models.setDefault')}
            </Button>
          ) : row.isDefault ? (
            t('ai.models.default')
          ) : (
            '—'
          ),
      },
      ...(props.platformAdmin
        ? [
            {
              title: t('common.actions'),
              key: 'actions',
              render: (_: unknown, row: AiModelView) => {
                const index = providerModels.findIndex((item) => item.id === row.id);
                return (
                  <Space size={2}>
                    <Button
                      type="text"
                      size="small"
                      aria-label={`${t('ai.models.moveModelUp')}: ${row.displayName}`}
                      icon={<ArrowUpOutlined />}
                      disabled={index <= 0 || busy !== null}
                      onClick={() => void moveModel(row, -1)}
                    />
                    <Button
                      type="text"
                      size="small"
                      aria-label={`${t('ai.models.moveModelDown')}: ${row.displayName}`}
                      icon={<ArrowDownOutlined />}
                      disabled={index < 0 || index >= providerModels.length - 1 || busy !== null}
                      onClick={() => void moveModel(row, 1)}
                    />
                    <Button
                      type="text"
                      size="small"
                      aria-label={`${t('ai.models.editModel')}: ${row.displayName}`}
                      icon={<EditOutlined />}
                      onClick={() => openModel(row)}
                    />
                    <Popconfirm
                      title={t('ai.models.deleteModelTitle', { name: row.displayName })}
                      description={t('ai.models.deleteModelBody')}
                      okText={t('ai.models.deleteOk')}
                      cancelText={t('common.rethink')}
                      onConfirm={() =>
                        runWrite(`model-delete:${row.id}`, () => deleteAiModel(row.id)).then(
                          (ok) => {
                            if (ok) {
                              setNotice(t('ai.models.deleted'));
                            }
                          },
                        )
                      }
                    >
                      <Button
                        type="text"
                        size="small"
                        danger
                        aria-label={`${t('ai.models.deleteModel')}: ${row.displayName}`}
                        icon={<DeleteOutlined />}
                      />
                    </Popconfirm>
                  </Space>
                );
              },
            },
          ]
        : []),
    ],
    [
      t,
      props.platformAdmin,
      busy,
      togglePlatformModel,
      props.canManageTenantModels,
      changePreference,
      providerModels,
      moveModel,
      openModel,
      runWrite,
      setNotice,
    ],
  );

  return (
    <Flex vertical gap={12}>
      <InlineFailures
        failures={[readFailure, writeFailure]}
        onRetry={() => {
          setWriteFailure(null);
          void reload();
        }}
      />
      {notice !== null ? (
        <Alert type="success" showIcon closable title={notice} onClose={() => setNotice(null)} />
      ) : null}
      <div className="lp-ai-config-grid">
        <Card
          className="lp-ai-providers"
          title={t('ai.models.providers')}
          extra={
            <Space>
              <Button
                type="text"
                size="small"
                icon={<ReloadOutlined />}
                aria-label={t('common.refresh')}
                loading={loading}
                onClick={() => void reload()}
              />
              {props.platformAdmin && providers.length > 0 ? (
                <Button
                  type="primary"
                  size="small"
                  icon={<PlusOutlined />}
                  onClick={() => openProvider(null)}
                >
                  {t('ai.models.addProvider')}
                </Button>
              ) : null}
            </Space>
          }
        >
          {/* The API Key password box makes Blink treat this page as a login form and fill the
              nearest text input with the saved site credential. Search semantics plus a
              read-only-until-focus guard keep that out; see styles.css for the native clear cross. */}
          <Input
            ref={providerSearchRef}
            allowClear
            prefix={<SearchOutlined />}
            type="search"
            name="ai-provider-search"
            autoComplete="off"
            role="searchbox"
            data-lpignore="true"
            data-1p-ignore="true"
            readOnly={!searchEditable}
            onFocus={() => setSearchEditable(true)}
            onBlur={() => setSearchEditable(false)}
            value={search}
            onChange={(event) => setSearch(event.target.value)}
            placeholder={t('ai.models.providerSearch')}
            aria-label={t('ai.models.providerSearch')}
          />
          <Flex vertical gap={4} className="lp-ai-provider-list">
            {filteredProviders.map((provider) => (
              <div
                key={provider.id}
                className={`lp-ai-provider-row ${provider.id === selectedId ? 'lp-ai-provider-row--selected' : ''}`}
              >
                <Button
                  type={provider.id === selectedId ? 'primary' : 'text'}
                  className="lp-ai-provider-select"
                  onClick={() => setSelectedId(provider.id)}
                >
                  <span className="lp-ai-provider-name">{provider.name}</span>
                  <span className="lp-ai-provider-code">{provider.providerCode}</span>
                </Button>
                {!provider.enabled ? <Tag>{t('ai.models.disabled')}</Tag> : null}
              </div>
            ))}
            {filteredProviders.length === 0 ? (
              <Flex vertical gap={8} align="flex-start">
                <Typography.Text type="secondary">
                  {providers.length === 0 ? t('ai.models.noProviders') : t('ai.models.noMatch')}
                </Typography.Text>
                {providers.length === 0 && props.platformAdmin ? (
                  <Button
                    size="small"
                    type="primary"
                    icon={<PlusOutlined />}
                    onClick={() => openProvider(null)}
                  >
                    {t('ai.models.addFirstProvider')}
                  </Button>
                ) : null}
              </Flex>
            ) : null}
          </Flex>
        </Card>
        <Flex vertical gap={12} className="lp-ai-provider-detail">
          {selected === null ? (
            <Card>
              <Typography.Text type="secondary">{t('ai.models.selectProvider')}</Typography.Text>
            </Card>
          ) : (
            <Card
              title={
                <Space wrap>
                  <span>{selected.name}</span>
                  <Typography.Text type="secondary">{selected.providerCode}</Typography.Text>
                  {!selected.enabled ? <Tag>{t('ai.models.providerDisabled')}</Tag> : null}
                </Space>
              }
              extra={
                props.platformAdmin ? (
                  <Space wrap>
                    <Switch
                      aria-label={`${t('ai.models.enabledField')}: ${selected.name}`}
                      checked={selected.enabled}
                      onChange={(checked) => void toggleProvider(selected, checked)}
                    />
                    <Button
                      size="small"
                      icon={<ArrowUpOutlined />}
                      aria-label={t('ai.models.moveProviderUp')}
                      disabled={sorted.findIndex((item) => item.id === selected.id) <= 0}
                      onClick={() => void moveProvider(selected, -1)}
                    />
                    <Button
                      size="small"
                      icon={<ArrowDownOutlined />}
                      aria-label={t('ai.models.moveProviderDown')}
                      disabled={
                        sorted.findIndex((item) => item.id === selected.id) >= sorted.length - 1
                      }
                      onClick={() => void moveProvider(selected, 1)}
                    />
                    <Button
                      size="small"
                      icon={<EditOutlined />}
                      onClick={() => openProvider(selected)}
                    >
                      {t('common.edit')}
                    </Button>
                    <Popconfirm
                      title={t('ai.models.deleteProviderTitle', { name: selected.name })}
                      description={t('ai.models.deleteProviderBody')}
                      okText={t('ai.models.deleteOk')}
                      cancelText={t('common.rethink')}
                      onConfirm={() =>
                        runWrite(`provider-delete:${selected.id}`, () =>
                          deleteAiProvider(selected.id),
                        ).then((ok) => {
                          if (ok) {
                            setNotice(t('ai.models.deleted'));
                          }
                        })
                      }
                    >
                      <Button size="small" danger icon={<DeleteOutlined />}>
                        {t('common.delete')}
                      </Button>
                    </Popconfirm>
                  </Space>
                ) : null
              }
            >
              <Flex vertical gap={12}>
                <Card size="small" title={t('ai.models.credential')}>
                  {!props.canManageTenantModels ? (
                    <Typography.Paragraph type="secondary">
                      {t('ai.models.credentialOwnerOnly')}
                    </Typography.Paragraph>
                  ) : null}
                  <Flex vertical gap={4}>
                    <Typography.Text type="secondary">{t('ai.models.baseUrl')}</Typography.Text>
                    <Typography.Text code aria-label={t('ai.models.baseUrl')}>
                      {selected.baseUrl}
                    </Typography.Text>
                  </Flex>
                  <Typography.Paragraph type="secondary">
                    {selected.hasCredential ? t('ai.models.hasKeyShort') : t('ai.models.noKey')}
                  </Typography.Paragraph>
                  {props.canManageTenantModels ? (
                    <Flex vertical gap={8}>
                      <Input.Password
                        name={`ai-key-${selected.id}`}
                        // Chrome's password manager treats this as the login form's password field
                        // and then fills the nearest visible text box with the site credential;
                        // new-password is the one attribute it never back-fills.
                        autoComplete="new-password"
                        aria-label={t('ai.models.apiKey')}
                        value={credentialKey}
                        onChange={(event) => setCredentialKey(event.target.value)}
                        placeholder={t('ai.models.apiKeyPlaceholder')}
                      />
                      <Typography.Text type="secondary">
                        {t('ai.models.apiKeyUnsavedTest')}
                      </Typography.Text>
                      <Space wrap>
                        <Button
                          type="primary"
                          loading={busy === `credential:${selected.id}`}
                          onClick={() => void saveCredential()}
                        >
                          {t('ai.models.saveKey')}
                        </Button>
                        <Button loading={busy === 'check'} onClick={() => void testCredential()}>
                          {busy === 'check' ? t('ai.models.testing') : t('ai.models.test')}
                        </Button>
                        {selected.hasCredential ? (
                          <Popconfirm
                            title={t('ai.models.clearKeyTitle')}
                            description={t('ai.models.clearKeyBody')}
                            okText={t('ai.models.clearKey')}
                            cancelText={t('common.rethink')}
                            onConfirm={() =>
                              void runWrite(`credential-delete:${selected.id}`, () =>
                                deleteAiCredential(selected.id),
                              )
                            }
                          >
                            <Button danger>{t('ai.models.clearKey')}</Button>
                          </Popconfirm>
                        ) : null}
                      </Space>
                    </Flex>
                  ) : null}
                  {check !== null ? (
                    <Alert
                      className="lp-ai-check-result"
                      type={check.ok ? 'success' : 'warning'}
                      showIcon
                      title={
                        check.ok
                          ? t('ai.models.testOk', { model: check.model ?? '' })
                          : t('ai.models.testFailed', {
                              category: t(`ai.check.category.${check.category}`),
                              detail: check.detail,
                            })
                      }
                      description={
                        check.ok && check.detail ? (
                          <span>{t('ai.models.testDetail', { detail: check.detail })}</span>
                        ) : undefined
                      }
                    />
                  ) : null}
                </Card>

                <Card
                  size="small"
                  title={t('ai.models.models')}
                  extra={
                    props.platformAdmin ? (
                      <Button
                        size="small"
                        type="primary"
                        icon={<PlusOutlined />}
                        onClick={() => openModel(null)}
                      >
                        {t('ai.models.addModel')}
                      </Button>
                    ) : null
                  }
                >
                  <Typography.Paragraph type="secondary">
                    {props.canManageTenantModels
                      ? t('ai.models.preferenceHint')
                      : t('ai.models.readOnlyTenant')}
                  </Typography.Paragraph>
                  <ReadableTable<AiModelView>
                    tableId="ai-models"
                    rowKey="id"
                    size="small"
                    pagination={false}
                    columns={columns}
                    reading={page.records}
                    loading={loading}
                    unreadText={t('common.loading')}
                    emptyText={t('ai.models.noModels')}
                    tableLayout="auto"
                    toolbarExtra={
                      <PageBar
                        page={page}
                        marginTop={0}
                        onChange={(current, size) => {
                          setPageNo(current);
                          setPageSize(size);
                        }}
                      />
                    }
                  />
                  {candidatePresets.length > 0 ? (
                    <Flex vertical gap={8} className="lp-ai-catalogue">
                      <Typography.Text type="secondary">
                        {t('ai.models.catalogueHint')}
                      </Typography.Text>
                      <Segmented
                        size="small"
                        value={modelTypeFilter ?? ''}
                        onChange={(value) =>
                          setModelTypeFilter(value === '' ? null : (value as AiModelType))
                        }
                        options={[
                          { label: t('common.all'), value: '' },
                          ...MODEL_TYPES.map((type) => ({
                            label: t(`ai.models.type.${type}`),
                            value: type,
                          })),
                        ]}
                      />
                      <Space wrap>
                        {candidatePresets.map((preset) => (
                          <Space key={preset.modelName} size={6} align="center">
                            <Tag>{t(`ai.models.type.${preset.modelType}`)}</Tag>
                            <Typography.Text code>{preset.modelName}</Typography.Text>
                            <Button size="small" onClick={() => openModel(null, preset)}>
                              {t('common.add')}
                            </Button>
                          </Space>
                        ))}
                      </Space>
                    </Flex>
                  ) : null}
                </Card>
              </Flex>
            </Card>
          )}
        </Flex>
      </div>

      <Modal
        open={providerEditor !== undefined}
        title={
          providerEditor === null
            ? t('ai.models.providerModal.createTitle')
            : t('ai.models.providerModal.editTitle')
        }
        okText={t('common.save')}
        cancelText={t('common.cancel')}
        confirmLoading={busy === 'provider-save'}
        onOk={() => void submitProvider()}
        onCancel={() => setProviderEditor(undefined)}
        destroyOnHidden
      >
        <InlineFailures failures={[modalError]} onRetry={() => {}} />
        {/* Keyed by editor state: every open mounts a fresh form carrying initialValues, so the
            dialog always opens pre-filled (a create defaults to the selected preset row). */}
        <Form
          key={
            providerEditor === null
              ? 'lp-ai-provider-new'
              : `lp-ai-provider-${providerEditor?.id ?? ''}`
          }
          form={providerForm}
          layout="vertical"
          preserve={false}
          initialValues={
            providerEditor === null
              ? newProviderValues(sorted.length)
              : providerEditor
                ? providerFormValues(providerEditor)
                : undefined
          }
        >
          {providerEditor === null ? (
            <Form.Item name="presetCode" label={t('ai.models.providerPreset')}>
              <Select
                showSearch
                allowClear
                placeholder={t('ai.models.providerPresetPlaceholder')}
                optionFilterProp="label"
                value={presetChoice}
                onChange={(value) => applyPreset(value)}
                options={[
                  ...PROVIDER_PRESETS.map((preset) => ({
                    value: preset.code,
                    label: `${t(providerNameKey(preset.code) ?? 'common.name')} · ${preset.code}`,
                  })),
                  { value: '__custom', label: t('ai.models.customProvider') },
                ]}
              />
            </Form.Item>
          ) : null}
          <Form.Item
            name="providerCode"
            label={t('ai.models.code')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Input
              disabled={
                providerEditor !== null ||
                (presetChoice !== undefined && presetChoice !== '' && presetChoice !== '__custom')
              }
            />
          </Form.Item>
          <Form.Item
            name="name"
            label={t('ai.models.name')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Input />
          </Form.Item>
          <Form.Item
            name="logoKey"
            label={t('ai.models.logoKey')}
            extra={t('ai.models.logoKeyHint')}
          >
            <Input />
          </Form.Item>
          <Form.Item
            name="baseUrl"
            label={t('ai.models.baseUrl')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Input placeholder="https://" />
          </Form.Item>
          <Form.Item
            name="capabilities"
            label={t('ai.models.capabilities')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Checkbox.Group
              options={MODEL_TYPES.map((type) => ({
                value: type,
                label: t(`ai.models.type.${type}`),
              }))}
            />
          </Form.Item>
          <Form.Item
            name="sortOrder"
            label={t('ai.models.sortOrder')}
            extra={t('ai.models.sortHint')}
          >
            <InputNumber min={0} precision={0} className="lp-ai-full-width" />
          </Form.Item>
          <Form.Item name="enabled" label={t('ai.models.enabledField')} valuePropName="checked">
            <Switch />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={modelEditor !== undefined}
        title={
          modelEditor === null
            ? t('ai.models.modelModal.createTitle')
            : t('ai.models.modelModal.editTitle')
        }
        okText={t('common.save')}
        cancelText={t('common.cancel')}
        confirmLoading={busy === 'model-save'}
        onOk={() => void submitModel()}
        onCancel={() => setModelEditor(undefined)}
        destroyOnHidden
      >
        <InlineFailures failures={[modalError]} onRetry={() => {}} />
        {/* Keyed by editor state, so each open mounts the form with initialValues: a create carries
            the selected provider and any preset candidate; an edit carries the row itself. */}
        <Form
          key={modelEditor === null ? 'lp-ai-model-new' : `lp-ai-model-${modelEditor?.id ?? ''}`}
          form={modelForm}
          layout="vertical"
          preserve={false}
          initialValues={
            modelEditor === null
              ? {
                  providerId: selected?.id,
                  modelType: modelSeed?.modelType ?? 'CHAT',
                  modelName: modelSeed?.modelName ?? '',
                  displayName: modelSeed?.modelName ?? '',
                  sortOrder: providerModels.length,
                  enabled: true,
                  toolCalling: false,
                }
              : modelEditor
                ? modelFormValues(modelEditor)
                : undefined
          }
        >
          <Form.Item
            name="providerId"
            label={t('ai.models.provider')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Select
              showSearch
              optionFilterProp="label"
              disabled={modelEditor === null}
              options={sorted.map((provider) => ({
                value: provider.id,
                label: `${provider.name} · ${provider.providerCode}`,
              }))}
            />
          </Form.Item>
          <Form.Item
            name="modelType"
            label={t('ai.models.modelType')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Select
              options={MODEL_TYPES.map((type) => ({
                value: type,
                label: t(`ai.models.type.${type}`),
              }))}
            />
          </Form.Item>
          <Form.Item
            name="modelName"
            label={t('ai.models.modelName')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Input />
          </Form.Item>
          <Form.Item
            name="displayName"
            label={t('ai.models.displayName')}
            rules={[{ required: true, message: t('ai.models.required') }]}
          >
            <Input />
          </Form.Item>
          <Form.Item
            name="sortOrder"
            label={t('ai.models.sortOrder')}
            extra={t('ai.models.sortHint')}
          >
            <InputNumber min={0} precision={0} className="lp-ai-full-width" />
          </Form.Item>
          <Form.Item name="enabled" label={t('ai.models.enabledField')} valuePropName="checked">
            <Switch />
          </Form.Item>
          <Form.Item
            name="toolCalling"
            label={t('ai.models.toolCalling')}
            extra={t('ai.models.toolCallingHint')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
        </Form>
      </Modal>
    </Flex>
  );
}

function sortedProviders(providers: AiProviderView[]): AiProviderView[] {
  return [...providers].sort((a, b) => a.sortOrder - b.sortOrder || a.name.localeCompare(b.name));
}
