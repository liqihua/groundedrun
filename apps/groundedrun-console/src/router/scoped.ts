// Business tabs represent modules. The address bar owns the current resource selection.
export function scopedRoute(name: unknown) {
  return ['knowledge', 'chat', 'agent', 'sources'].includes(String(name)) || String(name).startsWith('quality_');
}
