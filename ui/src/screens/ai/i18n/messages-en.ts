// English counterpart of the AI screen catalogue. Keep keys and placeholders aligned with zh.

export const aiEn = {
  'menu.ai': 'AI',
  'menu.ai.provider.write': 'Maintain the platform model catalogue',
  'menu.ai.tenantModel.write': 'Manage this tenant’s AI models',

  'ai.tabs.chat': 'Chat',
  'ai.tabs.models': 'Model settings',
  'ai.title': 'AI assistant',
  'ai.models.subtitle':
    'Maintain the platform catalogue, this tenant’s keys and model preferences.',

  'ai.source.PROVIDER': 'Platform model catalogue',
  'ai.source.LEGACY': 'Legacy AI_* variables',
  'ai.source.DEPLOYMENT': 'Deployment defaults',
  'ai.source.NONE': 'No configuration available',
  'ai.source.banner': 'Active source: {source}',
  'ai.source.model': 'Current model: {model}',
  'ai.source.noModel': 'No usable model has been resolved yet.',
  'ai.source.providerBody':
    'The catalogue and tenant preferences select usable models; missing keys or disabled models fall back to legacy variables and then deployment defaults.',
  'ai.source.legacyPresent':
    'Legacy AI_* variables are present; the new catalogue takes precedence and the old settings remain a fallback.',
  'ai.source.legacyOnly':
    'Legacy AI_* variables are currently in use; they remain as a fallback after the new catalogue is configured.',
  'ai.source.deployment': 'Deployment model properties are currently in use.',
  'ai.source.none':
    'Ask the tenant OWNER to configure a key, or ask a platform administrator to maintain the catalogue.',

  'ai.chat.model': 'Chat model',
  'ai.chat.default': 'Default (automatic fallback)',
  'ai.chat.defaultWithSource': 'Default · {source}',
  'ai.chat.new': 'New chat',
  'ai.chat.structured': 'Structured JSON',
  'ai.chat.structuredHint':
    'Ask for {answer: string}; valid JSON is formatted below and unparseable answers remain unchanged.',
  'ai.chat.messages': 'Conversation messages',
  'ai.chat.composer': 'Message composer',
  'ai.chat.placeholder': 'Type a message. Enter sends; Shift+Enter adds a line.',
  'ai.chat.send': 'Send',
  'ai.chat.stop': 'Stop',
  'ai.chat.stopped': 'Stopped; the output received so far is kept',
  'ai.chat.assistant': 'AI',
  'ai.chat.you': 'You',
  'ai.chat.copy': 'Copy',
  'ai.chat.copied': 'Copied',
  'ai.chat.emptyTitle': 'Start a conversation',
  'ai.chat.emptyBody':
    'Messages stay in memory on this page only. A new chat or refresh clears the context.',
  'ai.chat.noModelTitle': 'No chat model is currently available',
  'ai.chat.noModelOwner':
    'Enable a model and configure this tenant’s key in Model settings. Legacy variables or deployment defaults may still act as a fallback.',
  'ai.chat.noModelMember':
    'Ask the tenant OWNER to enable a model and configure a key, or ask a platform administrator to maintain the catalogue.',
  'ai.chat.goModels': 'Open model settings',
  'ai.chat.invalidJson': 'The answer is not valid JSON; the original text is shown below.',
  'ai.chat.readFailure':
    'The model list could not be read. Retry, or continue with the default fallback.',
  'ai.chat.retryRead': 'Retry model list',
  'ai.chat.sending': 'Waiting for the model',

  'ai.models.providers': 'Providers',
  'ai.models.providerSearch': 'Search provider name, code or base URL',
  'ai.models.addProvider': 'New provider',
  'ai.models.addFirstProvider': 'Add the first provider',
  'ai.models.editProvider': 'Edit provider',
  'ai.models.deleteProvider': 'Delete provider',
  'ai.models.moveProviderUp': 'Move provider up',
  'ai.models.moveProviderDown': 'Move provider down',
  'ai.models.noProviders': 'No providers yet. A platform administrator can add the first one.',
  'ai.models.noMatch': 'No provider matches the search.',
  'ai.models.selectProvider': 'Select a provider to view its credential and models.',
  'ai.models.enabled': 'Enabled',
  'ai.models.disabled': 'Disabled',
  'ai.models.providerDisabled': 'Provider disabled',
  'ai.models.code': 'Provider code',
  'ai.models.name': 'Provider name',
  'ai.models.logoKey': 'Logo key',
  'ai.models.baseUrl': 'Base URL',
  'ai.models.capabilities': 'Capabilities',
  'ai.models.sortOrder': 'Sort order',
  'ai.models.enabledField': 'Enabled',
  'ai.models.providerModal.createTitle': 'New AI provider',
  'ai.models.providerModal.editTitle': 'Edit AI provider',
  'ai.models.modelModal.createTitle': 'New AI model',
  'ai.models.modelModal.editTitle': 'Edit AI model',
  'ai.models.required': 'This field is required',
  'ai.models.sortHint': 'Lower values appear first; the up/down buttons can also save the order.',
  'ai.models.deleteProviderTitle': 'Delete provider {name}?',
  'ai.models.deleteProviderBody':
    'Providers referenced by tenant credentials or model preferences cannot be deleted; disable them instead.',
  'ai.models.deleteModelTitle': 'Delete model {name}?',
  'ai.models.deleteModelBody':
    'Models referenced by tenant preferences cannot be deleted; disable them instead.',
  'ai.models.deleteOk': 'Delete',

  'ai.models.credential': 'This tenant’s credential',
  'ai.models.credentialOwnerOnly':
    'Only the tenant OWNER can save, clear or test a key. Platform catalogue maintenance is separate.',
  'ai.models.hasKey': 'Key configured: {masked}',
  'ai.models.hasKeyShort':
    'A key is saved for this tenant; neither plaintext nor ciphertext is returned.',
  'ai.models.noKey': 'No key is configured for this tenant.',
  'ai.models.apiKey': 'API Key',
  'ai.models.apiKeyPlaceholder': 'Enter a new key; leave blank to keep the current one',
  'ai.models.apiKeyNeed': 'Enter an API key for the first configuration.',
  'ai.models.apiKeyUnchanged': 'Blank key input leaves the existing key unchanged.',
  'ai.models.apiKeyUnsavedTest':
    'A test using the key in the input performs this probe only and does not save it.',
  'ai.models.saveKey': 'Save key',
  'ai.models.clearKey': 'Clear key',
  'ai.models.clearKeyTitle': 'Clear this tenant’s key?',
  'ai.models.clearKeyBody':
    'New-catalogue models from this provider may become unavailable; legacy AI_* variables or deployment defaults may still be used as a fallback.',
  'ai.models.test': 'Test connection',
  'ai.models.testing': 'Testing',
  'ai.models.testResult': 'Connection test',
  'ai.models.testOk': 'Connection succeeded; model: {model}',
  'ai.models.testFailed': 'Test failed ({category}): {detail}',
  'ai.models.testDetail': 'Details: {detail}',

  'ai.models.models': 'Models',
  'ai.models.addModel': 'New model',
  'ai.models.editModel': 'Edit model',
  'ai.models.deleteModel': 'Delete model',
  'ai.models.moveModelUp': 'Move model up',
  'ai.models.moveModelDown': 'Move model down',
  'ai.models.noModels': 'This provider has no models yet.',
  'ai.models.modelName': 'Model name',
  'ai.models.displayName': 'Display name',
  'ai.models.modelType': 'Type',
  'ai.models.provider': 'Provider',
  'ai.models.platformEnabled': 'Platform enabled',
  'ai.models.tenantEnabled': 'Tenant enabled',
  'ai.models.default': 'Default',
  'ai.models.setDefault': 'Set default',
  'ai.models.usable': 'Usable',
  'ai.models.unusable': 'Unavailable',
  'ai.models.actions': 'Actions',
  'ai.models.preferenceHint':
    'Enabled models enter this tenant’s selector. Setting a default also enables it. P0 exposes no inference parameters.',
  'ai.models.readOnlyTenant':
    'You lack MANAGE_TENANT_AI_MODELS; you can view key status and the catalogue but cannot change preferences.',
  'ai.models.saved': 'Saved.',
  'ai.models.deleted': 'Deleted.',
  'ai.models.orderSaved': 'Order saved.',
  'ai.models.type.CHAT': 'Chat',
  'ai.models.type.EMBEDDING': 'Embedding',

  'ai.check.category.OK': 'Success',
  'ai.check.category.AUTH': 'Authentication failed',
  'ai.check.category.MODEL': 'Model unavailable',
  'ai.check.category.RATE_LIMIT': 'Rate limited or insufficient quota',
  'ai.check.category.TIMEOUT': 'Connection timed out',
  'ai.check.category.UNREACHABLE': 'Unreachable',
  'ai.check.category.INVALID_REQUEST': 'Invalid request',

  'ai.legacyVariables.title': 'Legacy AI_* variables detected',
  'ai.legacyVariables.body':
    'The new AI catalogue takes precedence over these legacy settings, which remain as a fallback. Open AI model settings to inspect the active source.',
  'ai.legacyVariables.action': 'Open AI model settings',

  'ai.stream.empty': 'The model returned no readable event stream.',
  'ai.stream.interrupted':
    'The answer stream was interrupted unexpectedly; output received so far is kept and you can resend.',
  'ai.stream.error': 'The model call failed: {code}',
} as const;
