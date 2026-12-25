// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  AiModelBody,
  AiModelType,
  AiModelView,
  AiProviderBody,
  AiProviderView,
} from '../../api/api';

export const MODEL_TYPES: AiModelType[] = ['CHAT', 'EMBEDDING'];

export type ProviderForm = {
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
export function providerFormValues(provider: AiProviderView): ProviderForm {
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

export function newProviderValues(sortCount: number): ProviderForm {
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

export type ModelForm = {
  providerId: string;
  modelType: AiModelType;
  modelName: string;
  displayName: string;
  sortOrder?: number;
  enabled?: boolean;
  toolCalling?: boolean;
};

export function modelFormValues(model: AiModelView): ModelForm {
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

export function providerBody(values: ProviderForm): AiProviderBody {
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

export function modelBody(values: ModelForm, existing?: AiModelView): AiModelBody {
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

export function sortedProviders(providers: AiProviderView[]): AiProviderView[] {
  return [...providers].sort((a, b) => a.sortOrder - b.sortOrder || a.name.localeCompare(b.name));
}
