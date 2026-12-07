import { getServiceBaseURL } from '@/utils/service';

const useProxy = import.meta.env.DEV && import.meta.env.VITE_HTTP_PROXY === 'Y';
export const { baseURL } = getServiceBaseURL(import.meta.env, useProxy);

export async function request<T>(url: string, options?: RequestInit): Promise<T> {
  const response = await fetch(url, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw new Error(problem.detail || `请求失败（${response.status}）`);
  }
  return response.json();
}
