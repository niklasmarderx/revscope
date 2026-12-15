import { Component, Input, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { McpClientService, McpTool } from '@niklascoding/ngx-mcp';
import { catchError, of } from 'rxjs';

@Component({
  selector: 'app-mcp-panel',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
    <div class="mcp-panel">
      <div class="mcp-header">
        <span class="mcp-label">MCP Tools</span>
        <span class="mcp-status" [class.connected]="connected()">
          {{ connected() ? 'Connected' : 'Disconnected' }}
        </span>
        @if (!connected()) {
          <button class="btn-connect" (click)="connect()">Connect</button>
        }
      </div>

      @if (connectError()) {
        <p class="mcp-error">{{ connectError() }}</p>
      }

      @if (connected()) {
        @if (tools().length === 0) {
          <p class="mcp-empty">No tools available.</p>
        } @else {
          <ul class="tool-list">
            @for (tool of tools(); track tool.name) {
              <li class="tool-item" [class.active]="selectedTool()?.name === tool.name"
                  (click)="selectTool(tool)">
                <span class="tool-name">{{ tool.name }}</span>
                @if (tool.description) {
                  <span class="tool-desc">{{ tool.description }}</span>
                }
              </li>
            }
          </ul>

          @if (selectedTool()) {
            <div class="tool-call">
              <label class="call-label">Arguments (JSON)</label>
              <textarea [(ngModel)]="argsJson" rows="4"
                        placeholder="{{ argsPlaceholder() }}"></textarea>
              <button class="btn-run" (click)="callTool()" [disabled]="calling()">
                {{ calling() ? 'Running…' : 'Run ' + selectedTool()!.name }}
              </button>
            </div>
          }

          @if (result() !== null) {
            <div class="tool-result">
              <span class="result-label">Result</span>
              <pre>{{ result() | json }}</pre>
            </div>
          }
        }
      }
    </div>
  `,
  styles: [`
    .mcp-panel { padding: 1rem 0; }
    .mcp-header { display: flex; align-items: center; gap: .75rem; margin-bottom: 1rem; }
    .mcp-label { font-weight: 600; font-size: .9rem; }
    .mcp-status { font-size: .75rem; padding: .2rem .6rem; border-radius: 100px;
      background: #2d3748; color: #718096; }
    .mcp-status.connected { background: #1a3a2a; color: #48bb78; }
    .btn-connect { margin-left: auto; padding: .3rem .8rem; background: #2563eb;
      color: #fff; border: none; border-radius: 6px; cursor: pointer; font-size: .8rem; }
    .mcp-error { color: #fc8181; font-size: .85rem; margin-bottom: .75rem; }
    .mcp-empty { color: #718096; font-size: .85rem; }
    .tool-list { list-style: none; padding: 0; margin: 0 0 1rem 0; display: flex; flex-direction: column; gap: .4rem; }
    .tool-item { padding: .6rem .8rem; border: 1px solid #2d3748; border-radius: 6px;
      cursor: pointer; transition: border-color .15s; }
    .tool-item:hover, .tool-item.active { border-color: #2563eb; }
    .tool-name { display: block; font-size: .85rem; font-weight: 500; }
    .tool-desc { display: block; font-size: .75rem; color: #718096; margin-top: .15rem; }
    .tool-call { display: flex; flex-direction: column; gap: .5rem; margin-bottom: 1rem; }
    .call-label { font-size: .75rem; color: #718096; text-transform: uppercase; letter-spacing: .05em; }
    textarea { background: #0d1117; border: 1px solid #2d3748; color: #e2e8f0;
      border-radius: 6px; padding: .5rem; font-family: monospace; font-size: .8rem;
      resize: vertical; width: 100%; box-sizing: border-box; }
    .btn-run { padding: .4rem 1rem; background: #2563eb; color: #fff; border: none;
      border-radius: 6px; cursor: pointer; font-size: .85rem; align-self: flex-start; }
    .btn-run:disabled { opacity: .5; cursor: not-allowed; }
    .tool-result { margin-top: .5rem; }
    .result-label { font-size: .75rem; color: #718096; text-transform: uppercase;
      letter-spacing: .05em; display: block; margin-bottom: .4rem; }
    pre { background: #0d1117; border: 1px solid #2d3748; padding: .75rem;
      border-radius: 6px; overflow: auto; font-size: .75rem; max-height: 240px; }
  `],
})
export class McpPanelComponent implements OnInit {
  @Input() context: Record<string, unknown> = {};

  private readonly mcp = inject(McpClientService);

  connected = signal(false);
  connectError = signal<string | null>(null);
  tools = signal<McpTool[]>([]);
  selectedTool = signal<McpTool | null>(null);
  argsJson = '{}';
  calling = signal(false);
  result = signal<unknown>(null);

  ngOnInit(): void {}

  connect(): void {
    this.connectError.set(null);
    this.mcp.connect().pipe(
      catchError((err) => {
        this.connectError.set(`Cannot connect: ${err.message ?? err}`);
        return of(undefined);
      }),
    ).subscribe((v) => {
      if (v === undefined) return;
      this.connected.set(true);
      this.loadTools();
    });
  }

  selectTool(tool: McpTool): void {
    this.selectedTool.set(tool);
    this.result.set(null);
    this.argsJson = JSON.stringify(this.context, null, 2);
  }

  argsPlaceholder(): string {
    const schema = this.selectedTool()?.inputSchema;
    if (!schema?.properties) return '{}';
    return JSON.stringify(
      Object.fromEntries(Object.keys(schema.properties).map((k) => [k, ''])),
      null, 2
    );
  }

  callTool(): void {
    const tool = this.selectedTool();
    if (!tool) return;
    let args: Record<string, unknown> = {};
    try { args = JSON.parse(this.argsJson); } catch { return; }
    this.calling.set(true);
    this.result.set(null);
    this.mcp.callTool(tool.name, args).pipe(
      catchError((err) => of({ error: err.message })),
    ).subscribe((r) => {
      this.result.set(r);
      this.calling.set(false);
    });
  }

  private loadTools(): void {
    this.mcp.listTools().pipe(
      catchError(() => of([])),
    ).subscribe((tools) => this.tools.set(tools));
  }
}
