import { getServiceBaseURL } from "@/utils/service";

const useProxy = import.meta.env.DEV && import.meta.env.VITE_HTTP_PROXY === "Y";
export const { baseURL } = getServiceBaseURL(import.meta.env, useProxy);
export const defaultLibrary = "00000000-0000-0000-0000-000000000001";

export function libraryId() {
  return (
    new URLSearchParams(location.search).get("libraryId") || defaultLibrary
  );
}

export function scopedUrl(url: string) {
  const scoped = new URL(url, location.origin);
  scoped.searchParams.set("libraryId", libraryId());
  return scoped.toString();
}

export async function apiFetch(url: string, options: RequestInit = {}) {
  const scoped =
    url.startsWith(baseURL + "/knowledge/") ||
    url.startsWith(baseURL + "/chat/");
  const headers = new Headers(options.headers);
  if (options.method && options.method !== "GET")
    headers.set("X-GroundedRun", "1");
  const response = await fetch(scoped ? scopedUrl(url) : url, {
    ...options,
    headers,
    credentials: "same-origin",
  });
  if (response.status === 403 && scoped)
    window.dispatchEvent(new Event("groundedrun:access-changed"));
  if (
    response.status === 401 &&
    (scoped || url.startsWith(baseURL + "/libraries"))
  )
    window.dispatchEvent(new Event("groundedrun:session-expired"));
  return response;
}

export async function request<T>(
  url: string,
  options?: RequestInit,
): Promise<T> {
  const response = await apiFetch(url, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw new Error(problem.detail || `请求失败（${response.status}）`);
  }
  if (response.status === 204 || response.headers.get("content-length") === "0")
    return undefined as T;
  return response.json();
}
