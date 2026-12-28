// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useState } from 'react';
import {
  isFailure,
  listKbDatasets,
  listSelectableMcpServers,
  type KbDatasetView,
  type McpSelectableServer,
} from '../../api/api';

/**
 * The chat composer's source selections: selectable MCP servers, KB datasets, the KB-search switch and
 * the structured-output switch. Both catalogues degrade to an empty picker when the caller lacks the
 * permission or the read fails.
 */
export function useAiChatSources(options: { canUseMcp: boolean; canUseKb: boolean }) {
  const { canUseMcp, canUseKb } = options;
  const [mcpServers, setMcpServers] = useState<McpSelectableServer[]>([]);
  const [selectedMcp, setSelectedMcp] = useState<string>();
  const [datasets, setDatasets] = useState<KbDatasetView[]>([]);
  const [selectedDatasets, setSelectedDatasets] = useState<string[]>([]);
  const [kbSearch, setKbSearch] = useState(false);
  const [structured, setStructured] = useState(false);

  useEffect(() => {
    if (!canUseKb) return;
    let active = true;
    void listKbDatasets('ACTIVE').then((answer) => {
      if (!active || isFailure(answer)) return;
      setDatasets(answer);
      setSelectedDatasets((current) =>
        current.filter((id) => answer.some((item) => item.id === id)),
      );
    });
    return () => {
      active = false;
    };
  }, [canUseKb]);

  useEffect(() => {
    if (!canUseMcp) return;
    let active = true;
    void listSelectableMcpServers().then((answer) => {
      if (!active || isFailure(answer)) return;
      setMcpServers(answer);
      setSelectedMcp((current) =>
        current && answer.some((server) => server.id === current) ? current : undefined,
      );
    });
    return () => {
      active = false;
    };
  }, [canUseMcp]);

  const selectMcp = useCallback((value?: string) => {
    setSelectedMcp(value);
    if (value) setStructured(false);
  }, []);
  const selectDatasets = useCallback((value: string[]) => {
    setSelectedDatasets(value);
    if (value.length > 0) setKbSearch(true);
  }, []);

  return {
    mcpServers,
    selectedMcp,
    selectMcp,
    datasets,
    selectedDatasets,
    selectDatasets,
    kbSearch,
    setKbSearch,
    structured,
    setStructured,
  };
}
