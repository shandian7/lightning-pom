// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AiModelType } from '../../api/api';
import type { MessageKey } from '../../i18n/i18n';

/**
 * The preset catalogue for the AI model configuration screen: which providers exist in the product
 * and which models each one offers. It is data, not policy - saving a provider or a model writes a
 * normal catalogue row (audited, editable, deletable), so the presets only remove the need to type
 * what everyone types. A provider or model outside this table is still reachable through the custom
 * entries.
 *
 * <p>The lists were reviewed against each vendor's model documentation (2026-11, mirroring the
 * reference implementation). Names drift upstream; a wrong entry here costs one wrong suggestion,
 * never a refusal - the platform directory stays the source of truth.
 */

export interface ProviderPreset {
  /** The value stored as ai_provider.provider_code; also the key of the display sentence. */
  code: string;
  /** The OpenAI-compatible endpoint the vendor documents; editable before saving. */
  baseUrl: string;
  capabilities: AiModelType[];
}

export interface ModelPreset {
  modelName: string;
  modelType: AiModelType;
}

export const PROVIDER_PRESETS: readonly ProviderPreset[] = [
  {
    code: 'openai',
    baseUrl: 'https://api.openai.com/v1',
    capabilities: ['CHAT', 'EMBEDDING'],
  },
  {
    code: 'deepseek',
    baseUrl: 'https://api.deepseek.com/v1',
    capabilities: ['CHAT'],
  },
  {
    code: 'aliyun',
    baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    capabilities: ['CHAT', 'EMBEDDING'],
  },
  {
    code: 'ark',
    baseUrl: 'https://ark.cn-beijing.volces.com/api/v3',
    capabilities: ['CHAT', 'EMBEDDING'],
  },
  {
    code: 'chatglm',
    baseUrl: 'https://open.bigmodel.cn/api/paas/v4',
    capabilities: ['CHAT', 'EMBEDDING'],
  },
  {
    code: 'kimi',
    baseUrl: 'https://api.moonshot.cn/v1',
    capabilities: ['CHAT'],
  },
  {
    code: 'siliconflow',
    baseUrl: 'https://api.siliconflow.cn/v1',
    capabilities: ['CHAT', 'EMBEDDING'],
  },
  {
    code: 'openrouter',
    baseUrl: 'https://openrouter.ai/api/v1',
    capabilities: ['CHAT'],
  },
  {
    code: 'gitee',
    baseUrl: 'https://ai.gitee.com/v1',
    capabilities: ['CHAT', 'EMBEDDING'],
  },
  {
    code: 'meituan',
    baseUrl: 'https://api.longcat.chat/openai',
    capabilities: ['CHAT'],
  },
  {
    code: 'ollama',
    // Loopback HTTP is the one non-HTTPS shape the deployment accepts, and only for local hosts.
    baseUrl: 'http://localhost:11434/v1',
    capabilities: ['CHAT', 'EMBEDDING'],
  },
];

export const MODEL_PRESETS: Record<string, readonly ModelPreset[]> = {
  meituan: [{ modelName: 'LongCat-2.5', modelType: 'CHAT' }],
  aliyun: [
    { modelName: 'qwen3.8-max', modelType: 'CHAT' },
    { modelName: 'qwen3.7-plus', modelType: 'CHAT' },
    { modelName: 'qwen3.8-flash', modelType: 'CHAT' },
    { modelName: 'qwen3.7-text-embedding', modelType: 'EMBEDDING' },
    { modelName: 'qwen3.7-text-embedding-flash', modelType: 'EMBEDDING' },
    { modelName: 'qwen3-vl-embedding', modelType: 'EMBEDDING' },
  ],
  ark: [
    { modelName: 'doubao-seed-2-1-pro-260915', modelType: 'CHAT' },
    { modelName: 'doubao-seed-2-1-lite-260915', modelType: 'CHAT' },
    { modelName: 'doubao-seed-2-1-turbo-260628', modelType: 'CHAT' },
    { modelName: 'deepseek-v4-1-flash-261017', modelType: 'CHAT' },
    { modelName: 'deepseek-v4-pro-ga-260813', modelType: 'CHAT' },
    { modelName: 'doubao-embedding-vision-251215', modelType: 'EMBEDDING' },
  ],
  deepseek: [
    { modelName: 'deepseek-flash', modelType: 'CHAT' },
    { modelName: 'deepseek-v4-pro', modelType: 'CHAT' },
  ],
  chatglm: [
    { modelName: 'glm-5.3', modelType: 'CHAT' },
    { modelName: 'glm-4.7-flash', modelType: 'CHAT' },
    { modelName: 'glm-5v-turbo', modelType: 'CHAT' },
    { modelName: 'embedding-3', modelType: 'EMBEDDING' },
  ],
  openai: [
    { modelName: 'gpt-6-astra', modelType: 'CHAT' },
    { modelName: 'gpt-6.1-sol', modelType: 'CHAT' },
    { modelName: 'gpt-6.1-terra', modelType: 'CHAT' },
    { modelName: 'gpt-6-luna', modelType: 'CHAT' },
    { modelName: 'text-embedding-3-small', modelType: 'EMBEDDING' },
    { modelName: 'text-embedding-3-large', modelType: 'EMBEDDING' },
  ],
  siliconflow: [
    { modelName: 'deepseek-ai/DeepSeek-V4.1-Flash', modelType: 'CHAT' },
    { modelName: 'deepseek-ai/DeepSeek-V4-Pro', modelType: 'CHAT' },
    { modelName: 'Qwen/Qwen3.6-27B', modelType: 'CHAT' },
    { modelName: 'Qwen/Qwen3-Embedding-8B', modelType: 'EMBEDDING' },
    { modelName: 'Qwen/Qwen3-Embedding-4B', modelType: 'EMBEDDING' },
    { modelName: 'Qwen/Qwen3-Embedding-0.6B', modelType: 'EMBEDDING' },
    { modelName: 'BAAI/bge-m3', modelType: 'EMBEDDING' },
  ],
  openrouter: [
    { modelName: 'openai/gpt-6.1-sol', modelType: 'CHAT' },
    { modelName: 'moonshotai/kimi-k3.1-pro', modelType: 'CHAT' },
    { modelName: 'deepseek/deepseek-v4.1-flash', modelType: 'CHAT' },
    { modelName: 'qwen/qwen3.8-flash', modelType: 'CHAT' },
  ],
  gitee: [
    { modelName: 'deepseek-v4.1-flash', modelType: 'CHAT' },
    { modelName: 'qwen3.8-flash', modelType: 'CHAT' },
    { modelName: 'GLM-5.3', modelType: 'CHAT' },
    { modelName: 'Qwen3-Embedding-8B', modelType: 'EMBEDDING' },
    { modelName: 'Qwen3-Embedding-4B', modelType: 'EMBEDDING' },
    { modelName: 'Qwen3-Embedding-0.6B', modelType: 'EMBEDDING' },
  ],
  kimi: [
    { modelName: 'kimi-k3.1-pro', modelType: 'CHAT' },
    { modelName: 'kimi-k3.1-pro-highspeed', modelType: 'CHAT' },
  ],
};

export function providerPreset(code: string): ProviderPreset | null {
  return PROVIDER_PRESETS.find((preset) => preset.code === code) ?? null;
}

/** The display sentence for a preset provider; null for codes outside the table (custom entries). */
const PROVIDER_NAME_KEYS: Record<string, MessageKey> = {
  openai: 'ai.presets.provider.openai',
  deepseek: 'ai.presets.provider.deepseek',
  aliyun: 'ai.presets.provider.aliyun',
  ark: 'ai.presets.provider.ark',
  chatglm: 'ai.presets.provider.chatglm',
  kimi: 'ai.presets.provider.kimi',
  siliconflow: 'ai.presets.provider.siliconflow',
  openrouter: 'ai.presets.provider.openrouter',
  gitee: 'ai.presets.provider.gitee',
  meituan: 'ai.presets.provider.meituan',
  ollama: 'ai.presets.provider.ollama',
};

export function providerNameKey(code: string): MessageKey | null {
  return PROVIDER_NAME_KEYS[code] ?? null;
}

export function modelPresets(code: string): readonly ModelPreset[] {
  return MODEL_PRESETS[code] ?? [];
}
