import { MinusOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Space, Tooltip } from 'antd';
import {
  useCallback,
  useEffect,
  memo,
  useMemo,
  useRef,
  useState,
  type PointerEvent as ReactPointerEvent,
  type WheelEvent,
} from 'react';
import { t, type MessageKey } from '../../i18n/i18n';
import { GRAPH_NODE_HEIGHT, GRAPH_NODE_WIDTH, type GraphPoint } from './graphModel';

export type CanvasNode = GraphPoint & {
  id: string;
  title: string;
  subtitle?: string;
  status?: string;
  parentId?: string | null;
  badges?: string[];
  blocked?: boolean;
  tooltip?: string;
};

export type CanvasEdge = {
  id: string;
  from: string;
  to: string;
  label?: string;
  state?: string;
};

type DragState = {
  start: GraphPoint;
  origins: Map<string, GraphPoint>;
  positions: Map<string, GraphPoint>;
};

type BoxState = {
  start: GraphPoint;
  current: GraphPoint;
};

type PanState = {
  start: GraphPoint;
  origin: GraphPoint;
};

const WIDTH = 960;
const HEIGHT = 520;

const BADGE_LETTERS: Record<string, string> = {
  MATRIX: 'M',
  FOR_EACH: 'E',
  WHILE: 'W',
  SUB: 'S',
  APPROVAL: 'A',
  RETRY: 'R',
  JOIN_ANY: 'J',
  JOIN_QUORUM: 'Q',
  LOCK: 'L',
  CONDITION: 'C',
  INSTANCES: 'N',
};

function badgeLetter(badge: string): string {
  return BADGE_LETTERS[badge] ?? badge.slice(0, 1).toUpperCase();
}

function badgeTitle(badge: string): string {
  return t(`pipelines.graph.badge.${badge}` as MessageKey);
}

export const PipelineGraphCanvas = memo(function PipelineGraphCanvas(props: {
  nodes: CanvasNode[];
  edges: CanvasEdge[];
  selectedIds?: string[];
  onSelect?: (ids: string[]) => void;
  onMove?: (positions: Record<string, GraphPoint>) => void;
  onConnect?: (from: string, to: string) => void;
  onEdgeSelect?: (edgeId: string | null) => void;
  selectedEdgeId?: string | null;
  readOnly?: boolean;
  criticalPathIds?: string[];
  label?: string;
}) {
  const svgRef = useRef<SVGSVGElement>(null);
  const dragRef = useRef<DragState | null>(null);
  const panRef = useRef<PanState | null>(null);
  // Touch is a first-class input on this canvas: one finger pans, two fingers pinch-zoom and pan
  // together. Without these maps a finger drag drew a selection box, which is a mouse gesture.
  const touches = useRef(new Map<number, GraphPoint>());
  const pinchRef = useRef<{
    distance: number;
    zoom: number;
    mid: GraphPoint;
    pan: GraphPoint;
  } | null>(null);
  const [preview, setPreview] = useState<Record<string, GraphPoint>>({});
  const [selectionBox, setSelectionBox] = useState<BoxState | null>(null);
  const [connectFrom, setConnectFrom] = useState<string | null>(null);
  const [zoom, setZoom] = useState(1);
  const [pan, setPan] = useState<GraphPoint>({ x: 0, y: 0 });
  const selectionBoxRef = useRef<BoxState | null>(null);
  const frameRef = useRef<number | null>(null);
  const pendingFrame = useRef<{
    preview?: Record<string, GraphPoint>;
    pan?: GraphPoint;
    selectionBox?: BoxState | null;
  }>({});
  const selected = useMemo(() => new Set(props.selectedIds ?? []), [props.selectedIds]);
  const critical = useMemo(() => new Set(props.criticalPathIds ?? []), [props.criticalPathIds]);
  const nodeById = useMemo(
    () => new Map(props.nodes.map((node) => [node.id, node])),
    [props.nodes],
  );
  const previewNodes = useMemo(() => {
    const nodes = new Map<string, CanvasNode>();
    for (const [id, position] of Object.entries(preview)) {
      const node = nodeById.get(id);
      if (node) nodes.set(id, { ...node, ...position });
    }
    return nodes;
  }, [nodeById, preview]);
  const displayNode = useCallback(
    (id: string) => previewNodes.get(id) ?? nodeById.get(id),
    [nodeById, previewNodes],
  );
  const positionOf = useCallback((node: CanvasNode) => preview[node.id] ?? node, [preview]);

  const flushFrame = useCallback(() => {
    if (frameRef.current !== null) {
      window.cancelAnimationFrame(frameRef.current);
      frameRef.current = null;
    }
    const next = pendingFrame.current;
    pendingFrame.current = {};
    if (next.preview !== undefined) {
      setPreview(next.preview);
    }
    if (next.pan !== undefined) {
      setPan(next.pan);
    }
    if (next.selectionBox !== undefined) {
      selectionBoxRef.current = next.selectionBox;
      setSelectionBox(next.selectionBox);
    }
  }, []);

  const scheduleFrame = useCallback(() => {
    if (frameRef.current !== null) {
      return;
    }
    frameRef.current = window.requestAnimationFrame(() => {
      frameRef.current = null;
      const next = pendingFrame.current;
      pendingFrame.current = {};
      if (next.preview !== undefined) {
        setPreview(next.preview);
      }
      if (next.pan !== undefined) {
        setPan(next.pan);
      }
      if (next.selectionBox !== undefined) {
        selectionBoxRef.current = next.selectionBox;
        setSelectionBox(next.selectionBox);
      }
    });
  }, []);

  useEffect(
    () => () => {
      if (frameRef.current !== null) {
        window.cancelAnimationFrame(frameRef.current);
      }
    },
    [],
  );

  const toGraph = (clientX: number, clientY: number): GraphPoint => {
    const svg = svgRef.current;
    if (!svg || typeof svg.getScreenCTM !== 'function') return { x: 0, y: 0 };
    const matrix = svg.getScreenCTM();
    if (!matrix) return { x: 0, y: 0 };
    const point = svg.createSVGPoint();
    point.x = clientX;
    point.y = clientY;
    const transformed = point.matrixTransform(matrix.inverse());
    return { x: transformed.x, y: transformed.y };
  };

  const selectNode = (id: string, additive: boolean) => {
    if (!props.onSelect) return;
    if (!additive) return props.onSelect([id]);
    props.onSelect(
      selected.has(id) ? [...selected].filter((key) => key !== id) : [...selected, id],
    );
  };

  const beginNodeDrag = (event: ReactPointerEvent<SVGGElement>, id: string) => {
    event.stopPropagation();
    if (props.readOnly) return selectNode(id, event.shiftKey);
    if (connectFrom) {
      if (connectFrom !== id) props.onConnect?.(connectFrom, id);
      setConnectFrom(null);
      return;
    }
    const ids = event.shiftKey
      ? [...new Set([...selected, id])]
      : selected.has(id)
        ? [...selected]
        : [id];
    props.onSelect?.(ids);
    const origins = new Map<string, GraphPoint>();
    for (const key of ids) {
      const node = displayNode(key);
      if (node) origins.set(key, { x: node.x, y: node.y });
    }
    dragRef.current = {
      start: toGraph(event.clientX, event.clientY),
      origins,
      positions: new Map(origins),
    };
    event.currentTarget.setPointerCapture?.(event.pointerId);
  };

  const beginBackground = (event: ReactPointerEvent<SVGSVGElement>) => {
    if (event.pointerType === 'touch') {
      event.currentTarget.setPointerCapture?.(event.pointerId);
      touches.current.set(event.pointerId, { x: event.clientX, y: event.clientY });
      if (touches.current.size === 1) {
        panRef.current = { start: { x: event.clientX, y: event.clientY }, origin: pan };
        pinchRef.current = null;
      } else if (touches.current.size === 2) {
        const [first, second] = [...touches.current.values()];
        if (first !== undefined && second !== undefined) {
          pinchRef.current = {
            distance: Math.max(1, Math.hypot(first.x - second.x, first.y - second.y)),
            zoom,
            mid: { x: (first.x + second.x) / 2, y: (first.y + second.y) / 2 },
            pan,
          };
          panRef.current = null;
        }
      }
      return;
    }
    if (event.button === 1) {
      panRef.current = { start: { x: event.clientX, y: event.clientY }, origin: pan };
      event.currentTarget.setPointerCapture?.(event.pointerId);
      return;
    }
    if (event.button !== 0 || props.readOnly) return;
    const start = toGraph(event.clientX, event.clientY);
    selectionBoxRef.current = { start, current: start };
    setSelectionBox(selectionBoxRef.current);
    if (!event.shiftKey) props.onSelect?.([]);
    event.currentTarget.setPointerCapture?.(event.pointerId);
  };

  const move = (event: ReactPointerEvent<SVGSVGElement>) => {
    if (event.pointerType === 'touch' && touches.current.has(event.pointerId)) {
      touches.current.set(event.pointerId, { x: event.clientX, y: event.clientY });
    }
    const pinch = pinchRef.current;
    if (pinch !== null && touches.current.size >= 2) {
      const [first, second] = [...touches.current.values()];
      if (first !== undefined && second !== undefined) {
        const distance = Math.max(1, Math.hypot(first.x - second.x, first.y - second.y));
        const mid = { x: (first.x + second.x) / 2, y: (first.y + second.y) / 2 };
        const nextZoom = Math.min(2, Math.max(0.35, pinch.zoom * (distance / pinch.distance)));
        setZoom(nextZoom);
        // The viewBox width is WIDTH / zoom, so a screen pixel is that much graph space; the midpoint
        // delta pans, which is what lets a two-finger gesture move and scale at the same time.
        const scale = WIDTH / nextZoom / (svgRef.current?.clientWidth || WIDTH);
        pendingFrame.current.pan = {
          x: pinch.pan.x - (mid.x - pinch.mid.x) * scale,
          y: pinch.pan.y - (mid.y - pinch.mid.y) * scale,
        };
        scheduleFrame();
        return;
      }
    }
    if (panRef.current) {
      const scale = WIDTH / zoom / (svgRef.current?.clientWidth || WIDTH);
      pendingFrame.current.pan = {
        x: panRef.current.origin.x - (event.clientX - panRef.current.start.x) * scale,
        y: panRef.current.origin.y - (event.clientY - panRef.current.start.y) * scale,
      };
      scheduleFrame();
      return;
    }
    const point = toGraph(event.clientX, event.clientY);
    if (dragRef.current) {
      const dx = point.x - dragRef.current.start.x;
      const dy = point.y - dragRef.current.start.y;
      const positions = new Map<string, GraphPoint>();
      for (const [id, origin] of dragRef.current.origins) {
        positions.set(id, { x: Math.max(0, origin.x + dx), y: Math.max(0, origin.y + dy) });
      }
      dragRef.current.positions = positions;
      pendingFrame.current.preview = Object.fromEntries(positions);
      scheduleFrame();
      return;
    }
    if (selectionBoxRef.current !== null) {
      const next = { ...selectionBoxRef.current, current: point };
      selectionBoxRef.current = next;
      pendingFrame.current.selectionBox = next;
      scheduleFrame();
    }
  };

  const end = (event: ReactPointerEvent<SVGSVGElement>) => {
    flushFrame();
    if (dragRef.current) {
      props.onMove?.(Object.fromEntries(dragRef.current.positions));
      dragRef.current = null;
      setPreview({});
    }
    if (selectionBoxRef.current) {
      const selectionBox = selectionBoxRef.current;
      const x = Math.min(selectionBox.start.x, selectionBox.current.x);
      const y = Math.min(selectionBox.start.y, selectionBox.current.y);
      const right = Math.max(selectionBox.start.x, selectionBox.current.x);
      const bottom = Math.max(selectionBox.start.y, selectionBox.current.y);
      const ids = props.nodes
        .filter((node) => {
          const position = positionOf(node);
          return (
            position.x < right &&
            position.x + GRAPH_NODE_WIDTH > x &&
            position.y < bottom &&
            position.y + GRAPH_NODE_HEIGHT > y
          );
        })
        .map((node) => node.id);
      props.onSelect?.(event.shiftKey ? [...new Set([...selected, ...ids])] : ids);
      selectionBoxRef.current = null;
      setSelectionBox(null);
    }
    if (event.pointerType === 'touch') {
      touches.current.delete(event.pointerId);
      if (touches.current.size < 2) {
        pinchRef.current = null;
      }
      if (touches.current.size === 1) {
        // Lifting one finger of a pinch leaves the other one panning, rather than dead until re-pressed.
        const only = [...touches.current.values()][0];
        if (only !== undefined) {
          panRef.current = { start: only, origin: pan };
        }
      } else if (touches.current.size === 0) {
        panRef.current = null;
      }
      return;
    }
    panRef.current = null;
  };

  const wheel = (event: WheelEvent<SVGSVGElement>) => {
    event.preventDefault();
    const next = Math.min(2, Math.max(0.35, zoom - event.deltaY * 0.001));
    setZoom(next);
  };

  // A connection mode with no way out but clicking a node is a trap: Esc is the one key every operator
  // tries, and it used to do nothing here.
  useEffect(() => {
    if (connectFrom === null) {
      return undefined;
    }
    const cancel = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setConnectFrom(null);
      }
    };
    window.addEventListener('keydown', cancel);
    return () => window.removeEventListener('keydown', cancel);
  }, [connectFrom]);

  const edgePath = (edge: CanvasEdge) => {
    const from = displayNode(edge.from);
    const to = displayNode(edge.to);
    if (!from || !to) return '';
    const startX = from.x + GRAPH_NODE_WIDTH;
    const startY = from.y + GRAPH_NODE_HEIGHT / 2;
    const endX = to.x;
    const endY = to.y + GRAPH_NODE_HEIGHT / 2;
    const bend = Math.max(36, Math.abs(endX - startX) / 2);
    return `M ${startX} ${startY} C ${startX + bend} ${startY}, ${endX - bend} ${endY}, ${endX} ${endY}`;
  };

  const minimapWidth = 180;
  const minimapHeight = 96;
  const bounds = useMemo(
    () =>
      props.nodes.reduce(
        (acc, node) => {
          const position = preview[node.id] ?? node;
          return {
            maxX: Math.max(acc.maxX, position.x + GRAPH_NODE_WIDTH),
            maxY: Math.max(acc.maxY, position.y + GRAPH_NODE_HEIGHT),
          };
        },
        { maxX: WIDTH, maxY: HEIGHT },
      ),
    [props.nodes, preview],
  );
  const miniScale = Math.min(minimapWidth / bounds.maxX, minimapHeight / bounds.maxY);

  const nodePaint = (node: CanvasNode) => {
    const failed = node.status === 'FAILED' || node.status === 'ABNORMAL';
    const waiting = node.status === 'WAITING_APPROVAL' || node.status === 'QUEUED';
    const active = node.status === 'RUNNING' || node.status === 'SUCCEEDED';
    const emphasized = selected.has(node.id) || critical.has(node.id) || failed || active;
    return {
      stroke: failed
        ? 'var(--lp-danger)'
        : waiting
          ? 'var(--lp-warning)'
          : emphasized
            ? 'var(--lp-accent)'
            : 'var(--lp-card-line)',
      strokeWidth: emphasized ? 2 : 1,
    };
  };

  return (
    <div className="pipeline-graph-canvas">
      <div className="pipeline-graph-toolbar">
        <Space>
          <Tooltip title={t('pipelines.graph.zoomOut')}>
            <Button
              size="small"
              icon={<MinusOutlined />}
              onClick={() => setZoom((value) => Math.max(0.35, value - 0.15))}
            />
          </Tooltip>
          <span className="pipeline-graph-zoom">{Math.round(zoom * 100)}%</span>
          <Tooltip title={t('pipelines.graph.zoomIn')}>
            <Button
              size="small"
              icon={<PlusOutlined />}
              onClick={() => setZoom((value) => Math.min(2, value + 0.15))}
            />
          </Tooltip>
          <Button
            size="small"
            onClick={() => {
              setZoom(1);
              setPan({ x: 0, y: 0 });
            }}
          >
            {t('pipelines.graph.reset')}
          </Button>
        </Space>
        {!props.readOnly ? (
          <span className="pipeline-graph-hint">{t('pipelines.graph.hint')}</span>
        ) : null}
      </div>
      <svg
        ref={svgRef}
        className="pipeline-graph-svg"
        viewBox={`${pan.x} ${pan.y} ${WIDTH / zoom} ${HEIGHT / zoom}`}
        aria-label={props.label ?? t('pipelines.graph.canvasLabel')}
        onPointerDown={beginBackground}
        onPointerMove={move}
        onPointerUp={end}
        onPointerCancel={end}
        onWheel={wheel}
      >
        <defs>
          <marker
            id="pipeline-arrow"
            markerWidth="8"
            markerHeight="8"
            refX="7"
            refY="4"
            orient="auto"
          >
            <path d="M0,0 L8,4 L0,8 z" fill="var(--lp-line-strong)" />
          </marker>
          <pattern id="pipeline-dots" width="20" height="20" patternUnits="userSpaceOnUse">
            <circle cx="1" cy="1" r="1" fill="var(--lp-line)" />
          </pattern>
        </defs>
        <rect x={-5000} y={-5000} width={10000} height={10000} fill="url(#pipeline-dots)" />
        {props.edges.map((edge) => {
          const from = displayNode(edge.from);
          const to = displayNode(edge.to);
          const onPath =
            critical.has(edge.from) && critical.has(edge.to) ? 'var(--lp-accent)' : null;
          const isSelected = props.selectedEdgeId === edge.id;
          const stroke = isSelected ? 'var(--lp-accent)' : (onPath ?? 'var(--lp-line-strong)');
          const waiting = edge.state === 'WAITING';
          const startX = (from?.x ?? 0) + GRAPH_NODE_WIDTH;
          const startY = (from?.y ?? 0) + GRAPH_NODE_HEIGHT / 2;
          const endX = to?.x ?? 0;
          const endY = (to?.y ?? 0) + GRAPH_NODE_HEIGHT / 2;
          return (
            <g key={edge.id}>
              {/* biome-ignore lint/a11y/useSemanticElements: SVG graph edges cannot be HTML buttons. */}
              <path
                d={edgePath(edge)}
                fill="none"
                stroke={stroke}
                strokeWidth={isSelected || onPath ? (onPath ? 2.5 : 3) : 1.5}
                strokeDasharray={waiting ? '6 4' : undefined}
                markerEnd="url(#pipeline-arrow)"
                role="button"
                tabIndex={isSelected ? 0 : -1}
                aria-label={edge.label ? `${edge.from}->${edge.to} ${edge.label}` : undefined}
                style={{ cursor: props.onEdgeSelect ? 'pointer' : undefined }}
                onPointerDown={(event) => {
                  if (!props.onEdgeSelect) return;
                  event.stopPropagation();
                  props.onEdgeSelect(edge.id);
                }}
              />
              {edge.label ? (
                <>
                  <rect
                    x={(startX + endX) / 2 - 34}
                    y={(startY + endY) / 2 - 9}
                    width={68}
                    height={16}
                    rx={8}
                    fill="var(--lp-panel)"
                    stroke="var(--lp-line)"
                    pointerEvents="none"
                  />
                  <text
                    x={(startX + endX) / 2}
                    y={(startY + endY) / 2 + 3}
                    textAnchor="middle"
                    fontSize={10}
                    fill="var(--lp-ink-3)"
                    pointerEvents="none"
                  >
                    {edge.label}
                  </text>
                </>
              ) : null}
            </g>
          );
        })}
        {props.nodes.map((base) => {
          const node = previewNodes.get(base.id) ?? base;
          return (
            // biome-ignore lint/a11y/useSemanticElements: SVG graph nodes cannot be HTML buttons.
            <g
              key={node.id}
              className={`pipeline-graph-node ${selected.has(node.id) ? 'is-selected' : ''} ${critical.has(node.id) ? 'is-critical' : ''}`}
              transform={`translate(${node.x} ${node.y})`}
              role="button"
              tabIndex={0}
              data-status={node.status ?? ''}
              aria-label={`${node.title}${node.subtitle ? `, ${node.subtitle}` : ''}`}
              onPointerDown={(event) => beginNodeDrag(event, node.id)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' || event.key === ' ') {
                  event.preventDefault();
                  selectNode(node.id, event.shiftKey);
                }
              }}
            >
              <title>{node.tooltip ?? node.subtitle ?? node.title}</title>
              <rect
                width={GRAPH_NODE_WIDTH}
                height={GRAPH_NODE_HEIGHT}
                rx={8}
                fill="var(--lp-card)"
                {...nodePaint(node)}
              />
              {node.blocked ? (
                <circle cx={16} cy={9} r={4} fill="var(--lp-warning)" data-graph-blocked />
              ) : null}
              {(node.badges ?? []).slice(0, 3).map((badge, badgeIndex) => (
                <g
                  key={badge}
                  transform={`translate(${GRAPH_NODE_WIDTH - 16 - badgeIndex * 20} 9)`}
                >
                  <circle r={8} fill="var(--lp-panel-2)" stroke="var(--lp-line-strong)" />
                  <text
                    textAnchor="middle"
                    y={3}
                    fontSize={9}
                    fontWeight={600}
                    fill="var(--lp-ink-3)"
                    pointerEvents="none"
                  >
                    {badgeLetter(badge)}
                  </text>
                  <title>{badgeTitle(badge)}</title>
                </g>
              ))}
              <text
                x={12}
                y={25}
                fill="var(--lp-ink)"
                fontSize={13}
                fontWeight={600}
                pointerEvents="none"
              >
                {node.title}
              </text>
              <text x={12} y={45} fill="var(--lp-ink-3)" fontSize={11} pointerEvents="none">
                {node.subtitle ?? node.status ?? ''}
              </text>
              {!props.readOnly ? (
                <>
                  <circle
                    cx={0}
                    cy={GRAPH_NODE_HEIGHT / 2}
                    r={5}
                    fill="var(--lp-panel)"
                    stroke="var(--lp-accent)"
                    strokeWidth={2}
                    cursor="crosshair"
                    data-graph-port
                    onPointerDown={(event) => {
                      event.stopPropagation();
                      if (connectFrom && connectFrom !== node.id)
                        props.onConnect?.(connectFrom, node.id);
                      setConnectFrom(null);
                    }}
                  />
                  <circle
                    cx={GRAPH_NODE_WIDTH}
                    cy={GRAPH_NODE_HEIGHT / 2}
                    r={5}
                    fill="var(--lp-panel)"
                    stroke="var(--lp-accent)"
                    strokeWidth={2}
                    cursor="crosshair"
                    data-graph-port
                    onPointerDown={(event) => {
                      event.stopPropagation();
                      setConnectFrom(node.id);
                    }}
                  />
                </>
              ) : null}
            </g>
          );
        })}
        {selectionBox ? (
          <rect
            x={Math.min(selectionBox.start.x, selectionBox.current.x)}
            y={Math.min(selectionBox.start.y, selectionBox.current.y)}
            width={Math.abs(selectionBox.current.x - selectionBox.start.x)}
            height={Math.abs(selectionBox.current.y - selectionBox.start.y)}
            fill="var(--lp-accent-soft-strong)"
            stroke="var(--lp-accent)"
            strokeDasharray="4 3"
          />
        ) : null}
      </svg>
      <svg
        className="pipeline-graph-minimap"
        width={minimapWidth}
        height={minimapHeight}
        viewBox={`0 0 ${minimapWidth} ${minimapHeight}`}
        aria-label={t('pipelines.graph.minimap')}
      >
        <rect width={minimapWidth} height={minimapHeight} fill="var(--lp-panel-2)" />
        {props.nodes.map((base) => {
          const node = previewNodes.get(base.id) ?? base;
          return (
            <rect
              key={node.id}
              x={node.x * miniScale}
              y={node.y * miniScale}
              width={GRAPH_NODE_WIDTH * miniScale}
              height={GRAPH_NODE_HEIGHT * miniScale}
              fill={selected.has(node.id) ? 'var(--lp-accent)' : 'var(--lp-line-strong)'}
            />
          );
        })}
        <rect
          x={-pan.x * zoom * miniScale}
          y={-pan.y * zoom * miniScale}
          width={WIDTH * miniScale}
          height={HEIGHT * miniScale}
          fill="none"
          stroke="var(--lp-accent)"
        />
      </svg>
      {connectFrom ? (
        <div className="pipeline-graph-connect" role="status">
          {t('pipelines.graph.connectTarget')}
        </div>
      ) : null}
    </div>
  );
});
