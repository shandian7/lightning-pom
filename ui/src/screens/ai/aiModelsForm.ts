// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  AiModelBody,
  AiModelType,
  AiModelView,
  AiProviderBody,
  AiProviderView,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { providerNameKey, providerPreset } from './presets';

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

/** The provider update that only flips its enabled flag; identity fields are copied verbatim. */
export function providerEnabledBody(provider: AiProviderView, enabled: boolean): AiProviderBody {
  return {
    providerCode: provider.providerCode,
    name: provider.name,
    logoKey: provider.logoKey,
    baseUrl: provider.baseUrl,
    capabilities: provider.capabilities,
    sortOrder: provider.sortOrder,
    enabled,
  };
}

/** The platform-model update that only flips its enabled flag. */
export function modelEnabledBody(model: AiModelView, enabled: boolean): AiModelBody {
  return {
    providerId: model.providerId,
    modelType: model.modelType,
    modelName: model.modelName,
    displayName: model.displayName,
    defaultParams: model.defaultParams,
    extData: model.extData,
    sortOrder: model.sortOrder,
    enabled,
  };
}

/** Swaps the ids at `index` and `target` in a displayed list, returning the new order for the sort API. */
export function reorderedIds<T extends { id: string }>(
  items: T[],
  index: number,
  target: number,
): string[] {
  const ids = items.map((item) => item.id);
  const moved = ids[index] as string;
  ids[index] = ids[target] as string;
  ids[target] = moved;
  return ids;
}

/** The provider form fields a preset selection fills in; a custom code only records itself. */
export function presetFormValues(code: string | undefined): Partial<ProviderForm> {
  const preset = code ? providerPreset(code) : null;
  if (preset === null) {
    return { presetCode: code ?? '' };
  }
  const nameKey = providerNameKey(preset.code);
  return {
    presetCode: preset.code,
    providerCode: preset.code,
    name: nameKey === null ? preset.code : t(nameKey),
    baseUrl: preset.baseUrl,
    capabilities: preset.capabilities,
  };
}
