// Run only against an isolated multi-tenant Vite console. Installs no dependencies in the application.
const assert = require('node:assert/strict');
const { randomUUID } = require('node:crypto');
const { chromium } = require('playwright-core');

const origin = process.env.GROUNDEDRUN_TEST_CONSOLE;
const password = process.env.GROUNDEDRUN_TEST_ADMIN_PASSWORD;
assert(origin && password && process.env.GROUNDEDRUN_TEST_MULTI_TENANT === '1');
const prefix = origin + '/proxy-default';
const suffix = randomUUID().slice(0, 8);
const company = '甲公司' + suffix;
const sibling = '乙公司' + suffix;
const analyst = 'analyst' + suffix;
const secret = randomUUID();
const errors = [];
const memory = process.env.GROUNDEDRUN_TEST_MEMORY === '1';
const traces = process.env.GROUNDEDRUN_TEST_TRACES === '1';
const button = (parent, name) => parent.getByRole('button', { name, exact: true });
const drawer = page => page.locator('.management');
const selected = page => Object.fromEntries(new URL(page.url()).searchParams);
const query = scope => '?' + new URLSearchParams(scope);

async function api(page, path, method = 'GET', data) {
  const response = await page.request.fetch(prefix + path, { method, data, headers: { 'X-GroundedRun': '1' } });
  assert(response.ok(), path + ' ' + response.status());
  const text = await response.text();
  return text && JSON.parse(text);
}
async function openPage(context) {
  const p = await context.newPage();
  p.setDefaultTimeout(12000);
  p.on('pageerror', e => errors.push(String(e)));
  p.on('request', req => {
    const url = new URL(req.url());
    if (!/^\/proxy-default\/(knowledge|chat)\//.test(url.pathname)) return;
    for (const key of ['tenantId', 'workspaceId', 'libraryId']) {
      if (!url.searchParams.has(key) || url.searchParams.get(key) !== selected(p)[key]) {
        errors.push('Mismatched ' + key + ' ' + url.pathname);
      }
    }
  });
  return p;
}
async function login(page, name, pass) {
  await page.goto(origin + '/login');
  await page.getByPlaceholder('用户名').fill(name);
  await page.getByPlaceholder('密码').fill(pass);
  await button(page, '登录').click();
  await page.locator('.empty').getByText('请选择租户', { exact: false }).first().waitFor();
}
async function pick(p, index, name) {
  const selector = p.locator('.pickers .el-select').nth(index);
  await selector.locator('.el-select__wrapper:not(.is-disabled)').click();
  await p.locator('.el-select-dropdown__item:visible').filter({ hasText: name }).first().click();
  await selector.locator('.el-select__selected-item').filter({ hasText: name }).first().waitFor();
}
async function close(p) {
  await p.locator('.el-drawer__close-btn:visible').click();
  await drawer(p).waitFor({ state: 'hidden' });
}
async function create(p, panel, name) {
  await button(p, panel).click();
  await drawer(p).getByPlaceholder(panel === '租户管理' ? '租户名称' : '工作空间名称').fill(name);
  await drawer(p).getByPlaceholder('首任管理员用户名').fill('admin');
  await button(drawer(p), '创建').click();
  await drawer(p).locator('li').filter({ hasText: name }).waitFor();
  await close(p);
}
async function member(p, panel) {
  await button(p, panel).click();
  await drawer(p).getByPlaceholder('成员用户名').fill(analyst);
  await button(drawer(p), '保存成员').click();
  await drawer(p).locator('li').filter({ hasText: analyst }).waitFor();
  await close(p);
}
async function addLibrary(p, amount) {
  await button(p, '新建知识库').click();
  const box = p.locator('.el-message-box:visible');
  await box.locator('input').fill('产品手册');
  await box.locator('.el-button--primary').click();
  await p.locator('main.library').waitFor();
  await p.locator('input[type=file]').first().setInputFiles({
    name: 'policy.md', mimeType: 'text/markdown',
    buffer: Buffer.from(`# 杭州差旅\n去杭州出差，员工住宿费报销上限为每人每晚 ${amount} 元。`)
  });
  await p.locator('.chunk').filter({hasText: amount}).first().waitFor({ timeout: 30000 });
  await p.locator('.document').filter({hasText: '可检索'}).waitFor();
  const scope = selected(p);
  const link = await p.getByText('下载原件', {exact:true}).getAttribute('href');
  assert.deepEqual(Object.fromEntries(new URL(link).searchParams), scope);
  const original = await p.request.get(link);
  assert((await original.text()).includes(amount));
  return scope;
}
async function see(p, marker, absent) {
  await p.locator('.chunk').filter({hasText:marker}).first().waitFor();
  assert(!(await p.locator('main.library').innerText()).includes(absent));
}
async function menu(p, name) {
  await p.locator('.el-menu-item').filter({ hasText: name }).first().click();
}
async function hold(p, path) {
  // Delay delivery of an actual server response, then verify its AbortSignal on navigation.
  await p.evaluate(fragment => {
    const send = window.fetch;
    window.fetch = async (url, options) => {
      if (!String(url).includes(fragment) || options?.method !== 'POST') return send(url, options);
      window.fetch = send;
      const response = await send(url, options);
      window.holdSignal = options.signal;
      await new Promise(resolve => { window.releaseResponse = resolve; });
      return response;
    };
  }, path);
}
async function interrupt(p, index, label) {
  await p.waitForFunction(() => window.releaseResponse !== undefined);
  await pick(p, index, label);
  assert(await p.evaluate(() => {
    window.releaseResponse();
    delete window.releaseResponse;
    return window.holdSignal.aborted;
  }));
}

async function checkModels(p) {
  const drawer = p.locator('.models');
  await button(p, '模型与用量').click();
  await drawer.getByText('工作空间聊天模型').waitFor();
  const fields = drawer.locator('.el-input-number input');
  await fields.nth(0).fill('2.5');
  await fields.nth(1).fill('5');
  await fields.nth(2).fill('1');
  await fields.nth(2).blur();
  await button(drawer, '保存配置').click();
  await drawer.getByText('已保存，新任务将使用当前配置。').waitFor();
  await button(drawer, '测试连接').click();
  await drawer.getByText('测试调用成功').waitFor();
  await button(drawer, '测试连接').click();
  await drawer.getByText('本月模型调用次数已达上限').first().waitFor();
  await drawer.getByRole('tab', {name:'用量与费用'}).click();
  await drawer.getByText(/拦截 1/).waitFor();
  await drawer.getByText('连接 · 测试').first().waitFor();
  assert.equal(await drawer.locator('.stats strong').first().innerText(), '1');
  await drawer.getByRole('tab', {name:'模型配置'}).click();
  await fields.nth(2).fill('');
  await fields.nth(2).blur();
  await button(drawer, '保存配置').click();
  await drawer.getByText('已保存，新任务将使用当前配置。').waitFor();
  await close(p);
  await drawer.waitFor({state:'hidden'});
  console.log('Workspace model settings, connection probe, monthly limit and usage passed');
}

async function checkMemories(p, app = false) {
  const panel = p.locator('.memory-manager');
  const title = app ? '文档' : '杭州';
  const fact = panel.locator('article').filter({hasText: title});
  const enabled = p.getByRole('switch', {name:'使用个人记忆'});
  assert.equal(await enabled.isChecked(), false);
  await button(p, '记忆管理').click();
  await panel.getByText('当前范围还没有记忆').waitFor();
  await panel.getByPlaceholder('主题，例如：出差目的地').fill(title);
  await panel.getByPlaceholder('填写已确认的个人事实或偏好').fill('偏好简洁回答');
  await button(panel,'保存事实').click();
  await fact.getByText('已启用').waitFor();
  await button(fact,'编辑').click();
  await panel.getByPlaceholder('填写已确认的个人事实或偏好').fill('偏好简短的中文回复');
  await button(panel,'保存修改').click();
  await fact.getByText('偏好简短的中文回复').waitFor();
  await button(fact,'停用').click();
  await fact.getByText('已停用').waitFor();
  await button(fact,'启用').click();
  await fact.getByText('已启用').waitFor();
  await panel.getByPlaceholder('输入问题或任务，预览命中的记忆').fill(title);
  await button(panel,'预览召回').click();
  await panel.locator('.results').filter({hasText:'标题命中'}).waitFor();
  await close(p);
  await panel.waitFor({state:'detached'});
  await p.locator('.el-switch').filter({hasText:'使用个人记忆'}).locator('.el-switch__core').click();
  assert.equal(await enabled.isChecked(), true);
}

async function checkSummary(p) {
  await p.getByText('本次召回 1 条记忆').waitFor();
  await button(p,'记忆管理').click();
  const panel = p.locator('.memory-manager');
  await button(panel,'生成会话摘要').click();
  const summary = panel.locator('article').filter({hasText:'会话摘要'});
  await summary.getByText('杭州出差住宿费上限是多少？').waitFor();
  await button(summary,'删除').click();
  await button(p.locator('.el-message-box:visible'),'确认删除').click();
  await summary.waitFor({state:'detached'});
  await close(p);
  await panel.waitFor({state:'detached'});
}

async function checkAgents(p) {
  const panel = p.locator('.studio');
  const manage = () => button(p, 'Agent 与 Prompt 管理').click();
  const confirmChange = async (action, expected) => {
    await button(panel, action).click();
    await button(p.locator('.el-message-box:visible'), '确认').click();
    await panel.getByText(expected, {exact:true}).waitFor();
  };
  const select = async name => {
    await p.locator('.agent-select .el-select__wrapper').click();
    await p.locator('.el-select-dropdown__item:visible').filter({hasText:name}).click();
  };
  await manage();
  await panel.getByPlaceholder('例如 文档巡检助手').fill('文档巡检');
  await panel.locator('textarea').fill('列出{{scope}}全部文档，只调用 listDocuments，keyword 传空字符串。');
  await panel.getByPlaceholder('填写变量值').fill('本库');
  await panel.locator('summary').click();
  await panel.getByText(/列出本库全部文档/).first().waitFor();
  await button(panel, '保存草稿').click();
  await panel.getByText(/已保存草稿 v1/).waitFor();
  await button(panel, '调试草稿').click();
  await p.locator('#agent-task').fill('列出所有文档。');
  await button(p, '运行草稿').click();
  await p.locator('.answer').filter({hasText:'policy.md'}).waitFor({timeout:60000});
  await p.locator('.decision').filter({hasText:'草稿调试 v1'}).waitFor();
  await manage();
  await confirmChange('发布版本', '已上线 v1。');
  await panel.getByPlaceholder('填写变量值').fill('本知识库的');
  await button(panel, '保存草稿').click();
  await panel.getByText(/已保存草稿 v2/).waitFor();
  await confirmChange('发布版本', '已上线 v2。');
  await panel.getByRole('tab',{name:'版本对比'}).click();
  await button(panel, '对比 v1').click();
  await panel.locator('.compare').filter({hasText:'列出本知识库的全部文档'}).waitFor();
  await panel.locator('.compare').filter({hasText:'列出本库全部文档'}).waitFor();
  await confirmChange('回滚到 v1', '已上线 v1。');
  await panel.getByRole('tab',{name:'发布记录'}).click();
  await panel.getByText('回滚 v1', {exact:true}).waitFor();
  await close(p);
  await panel.waitFor({state:'detached'});
  await select('文档巡检 · v1');
  if (memory) await checkMemories(p, true);
  await p.locator('#agent-task').fill('列出所有文档。');
  await button(p,'运行 Agent').click();
  await p.locator('.answer').filter({hasText:'policy.md'}).waitFor({timeout:60000});
  await p.locator('.decision').filter({hasText:'发布版本 v1'}).waitFor();
  if (memory) await p.getByText('本次召回 1 条记忆').waitFor();
  await manage();
  await confirmChange('下架', '已下架，版本历史已保留。');
  await close(p);
  await panel.waitFor({state:'detached'});
  await select('内置诊断助手');
  console.log('Prompt preview, debug, publish, compare, rollback, live execution and offline passed');
}

async function viewTrace(page, parent, expected) {
  await button(parent, '查看执行追踪').click();
  const trace = page.locator('.trace-explorer');
  await trace.getByText('阶段时间线').waitFor();
  await trace.locator('tbody').getByText(expected).first().waitFor();
  await trace.locator('summary').first().click();
  await trace.getByText(/每百万 Token/).first().waitFor();
  await page.locator('.el-drawer').filter({has:trace}).locator('.el-drawer__close-btn').click();
  await trace.waitFor({ state:'detached' });
}

async function checkEvaluationCenter(p, scope) {
  const datasets = '/chat/evaluation/datasets';
  const question = '杭州出差住宿费上限是多少？';
  const [hit] = await api(p, '/knowledge/search'+query(scope), 'POST', {question});
  const set = await api(p, datasets+query(scope), 'POST', {name:'控制台验收'});
  await api(p, datasets+'/'+set.id+'/cases'+query(scope),'POST',{
    question, expectedAnswer:'450', expectedChunkIds:[hit.chunkId]
  });
  await p.goto(origin+'/quality/jobs'+query(scope));
  await button(p,'新建问答评测').click();
  const dialog = p.locator('.el-dialog:visible');
  const selected = dialog.locator('.el-checkbox.is-checked').filter({hasText:/重排/});
  await selected.first().waitFor();
  assert.equal(await selected.count(),2);
  await selected.first().click();
  await selected.first().click();
  await dialog.getByText(/预计执行\s*1\s*次问答/).waitFor();
  await button(dialog,'启动评测').click();
  const center = p.locator('.evaluation .center');
  await center.getByText('1 条待复核').waitFor({timeout:60000});
  await center.getByRole('tab',{name:'逐题复核'}).click();
  await button(center,'开始复核').click();
  await dialog.locator('.response').filter({hasText:'450'}).waitFor();
  assert(await button(dialog,'保存复核').isDisabled());
  await dialog.getByText('正确且完整',{exact:true}).click();
  await dialog.getByText('支撑对应结论',{exact:true}).click();
  await dialog.getByPlaceholder(/填写复核理由/).fill('原文与回答均为 450 元。');
  await button(dialog,'保存复核').click();
  await button(center,'修改复核').waitFor();
  await center.getByRole('tab',{name:'指标与用量'}).click();
  const scores = center.locator('.scores tbody tr').first().locator('td');
  await scores.nth(3).filter({hasText:'100.0%'}).waitFor();
  await scores.nth(4).filter({hasText:'100.0%'}).waitFor();
  await button(p,'新建 Agent 评测').click();
  await dialog.locator('textarea').fill('请查找 policy.md，检查文档解析和索引状态。');
  await dialog.getByPlaceholder(/摘要必须包含/).first().fill('policy.md');
  await button(dialog,'运行 2 次诊断').click();
  await center.getByText('多步骤任务完成率',{exact:true}).waitFor({timeout:20000});
  await center.locator('.scores tbody').getByText('100.0%',{exact:true}).first().waitFor({timeout:30000});
  await center.getByRole('tab',{name:'核对执行步骤'}).click();
  await center.locator('.trial').nth(1).getByText('步骤 2').waitFor();
  await center.getByRole('tab',{name:'成本与质量回归'}).click();
  await button(center,'执行回归检查').click();
  await center.getByText('回归检查 · 通过').waitFor();
  const download = p.waitForEvent('download');
  await button(center,'下载对比报告').click();
  const report = JSON.parse(require('node:fs').readFileSync(await (await download).path(),'utf8'));
  assert.equal(report.status,'passed');
  assert.equal(report.changes.length,1);
  assert(!JSON.stringify(report).includes('policy.md'));
  await button(center,'复用本批任务').click();
  assert.equal(await dialog.locator('textarea').inputValue(), '请查找 policy.md，检查文档解析和索引状态。');
  await button(dialog,'取消').click();
  await dialog.waitFor({state:'hidden'});
  console.log('Evidence review, Agent tasks, step checks, regression and replay passed');
}

async function checkTraces(page) {
  await button(page,'执行追踪').click();
  const trace = page.locator('.trace-explorer');
  await trace.locator('tbody tr button').first().click();
  await trace.getByText('阶段时间线').waitFor();
  const id = await trace.locator('code').innerText();
  await button(trace,'返回列表').click();
  await trace.getByPlaceholder('完整 Run ID').fill(id);
  await button(trace,'查询追踪').click();
  await trace.locator('tbody tr').filter({hasText:id.slice(0,8)}).waitFor();
  assert.equal(await trace.locator('tbody tr').count(),1);
  await close(page);
  await trace.waitFor({state:'detached'});
  await button(page,'租户成本').click();
  const costs = page.locator('.tenant-costs');
  await costs.getByText('按调用用途汇总').waitFor();
  await costs.locator('tbody').getByText('Agent',{exact:true}).waitFor();
  await costs.locator('input').fill('2000-01');
  await costs.getByText('本月暂无模型调用记录').waitFor();
  await close(page);
  await costs.waitFor({state:'detached'});
  console.log('Trace links, timeline, ledger, run ID filter and monthly tenant costs passed');
}

async function checkMcp(p) {
  const panel = p.locator('.mcp-panel');
  await button(p,'MCP 服务').click();
  await button(panel,'注册并发现').click();
  await panel.getByText(/注册成功/).waitFor();
  await button(panel,'测试连接').click();
  await panel.getByText(/连接成功，远端提供 4 个工具/).waitFor();
  await button(panel,'刷新工具').click();
  await panel.getByText(/工具已刷新/).waitFor();
  const lookup = panel.locator('article').filter({hasText:'lookup'});
  assert.equal(await button(panel,'保存授权').count(),1);
  await button(lookup,'保存授权').click();
  await button(lookup,'撤销授权').waitFor();
  await close(p);
  await panel.waitFor({state:'detached'});
  await button(p,'Agent 与 Prompt 管理').click();
  const studio = p.locator('.studio');
  await button(studio,'新建 Agent').click();
  await studio.getByPlaceholder('例如 文档巡检助手').fill('差旅查询');
  await studio.locator('textarea').fill('查询差旅额度时必须调用已提供的 MCP 工具。city 只填城市名，查询一次后立即完成。');
  await studio.locator('.el-checkbox').filter({hasText:'查找文档'}).click();
  await studio.locator('.el-checkbox').filter({hasText:'handbook / lookup'}).click();
  await button(studio,'保存草稿').click();
  await studio.getByText(/已保存草稿 v1/).waitFor();
  await button(studio,'调试草稿').click();
  await p.locator('.agent-hint').filter({hasText:'外部工具 handbook / lookup'}).waitFor();
  await p.locator('#agent-task').fill('查询杭州差旅额度');
  await button(p,'运行草稿').click();
  await p.locator('.trace').getByText('杭州差旅上限 485 元').waitFor({timeout:60000});
  await p.locator('.decision').filter({hasText:'草稿调试 v1'}).waitFor();
  if (traces) await viewTrace(p, p.locator('.decision'), 'handbook / lookup');
  await button(p,'MCP 服务').click();
  await button(lookup,'撤销授权').click();
  await panel.getByText('已撤销授权。').waitFor();
  await button(panel,'停用服务').click();
  await button(panel,'移除服务').click();
  await button(p.locator('.el-message-box:visible'),'确认移除').click();
  await panel.getByText('服务已移除。').waitFor();
  await close(p);
  await panel.waitFor({state:'detached'});
  await p.locator('.agent-select .el-select__wrapper').click();
  await p.locator('.el-select-dropdown__item:visible').filter({hasText:'内置诊断助手'}).click();
  console.log('MCP registration, discovery, library grant, model dispatch, revocation and removal passed');
}

async function checkSkills(p, browser, scope) {
  const writer = 'writer' + suffix;
  const team = '/tenants/' + scope.tenantId;
  await api(p, '/auth/register', 'POST', {userName:writer, password:secret});
  await api(p, team+'/members', 'POST', {username:writer, role:'TENANT_MEMBER'});
  await api(p, team+'/workspaces/'+scope.workspaceId+'/members/'+writer,'PUT',{role:'WORKSPACE_MEMBER'});
  await api(p, '/libraries/'+scope.libraryId+'/members','PUT',{username:writer,role:'EDITOR'});
  const context = await browser.newContext();
  const editor = await openPage(context);
  await login(editor,writer,secret);
  await editor.goto(origin+'/agent'+query(scope));
  await button(editor,'Skills 管理').click();
  const manager = editor.locator('.skills');
  const source = Buffer.from('---\nname: document-check\ndescription: 列出知识库最近文档\nmetadata:\n  keywords: "列出,文档巡检"\n---\n请使用 listDocuments，keyword 传空字符串。查询一次后立即完成。');
  await manager.getByText(/本库暂无技能/).waitFor();
  await manager.locator('input[type=file]').setInputFiles({name:'SKILL.md',mimeType:'text/markdown',buffer:source});
  await manager.getByText(/已提交新版本/).waitFor();
  assert.equal(await button(manager,'审核通过').count(),0);
  const downloading = editor.waitForEvent('download');
  await button(manager,'下载原包').click();
  const file = await downloading;
  assert.deepEqual(require('node:fs').readFileSync(await file.path()), source);
  await context.close();

  const panel = p.locator('.skills');
  await button(p,'Skills 管理').click();
  await panel.getByPlaceholder('填写审核意见').fill('已核对只读工具和用途');
  await button(panel,'审核通过').click();
  await button(panel,'启用此版本').click();
  await panel.getByText(/已启用所选版本/).waitFor();
  await close(p);
  await panel.waitFor({state:'detached'});
  await button(p,'Agent 与 Prompt 管理').click();
  const studio = p.locator('.studio');
  await button(studio,'新建 Agent').click();
  await studio.getByPlaceholder('例如 文档巡检助手').fill('文档巡检助手');
  await studio.locator('.el-checkbox').filter({hasText:'document-check'}).click();
  await button(studio,'保存草稿').click();
  await studio.getByText(/已保存草稿 v1/).waitFor();
  await button(studio,'调试草稿').click();
  await p.locator('#agent-task').fill('列出所有文档。');
  await button(p,'运行草稿').click();
  await p.locator('.decision').filter({hasText:'已加载技能 document-check · v1 · 关键词匹配'}).waitFor({timeout:60000});
  await p.locator('.answer').filter({hasText:'policy.md'}).waitFor();
  if (traces) await viewTrace(p, p.locator('.decision'), /document-check v1/);
  await button(p,'Skills 管理').click();
  await button(panel,'停用技能').click();
  await button(p.locator('.el-message-box:visible'),'确认更新').click();
  await panel.getByText('已停用技能。').waitFor();
  await close(p);
  await panel.waitFor({state:'detached'});
  console.log('Two-account skill upload, download, review, enable, binding, live model load and disable passed');
}

async function run(browser) {
  const admin = await browser.newContext();
  const p = await openPage(admin);
  await login(p, 'admin', password);
  await api(p, '/auth/register', 'POST', {userName: analyst, password: secret});
  await create(p, '租户管理', company);
  await create(p, '租户管理', sibling);
  await pick(p, 0, company);
  await member(p, '租户成员');
  await create(p, '工作空间', '工程部');
  await pick(p, 1, '默认工作空间');
  await member(p, '空间成员');
  await checkModels(p);
  const a = await addLibrary(p, '450');
  await member(p, '知识库成员');
  const audit = p.locator('.audit');
  await button(p, '平台审计').click();
  await audit.getByText('创建租户', {exact:true}).first().waitFor();
  assert(!(await audit.innerText()).includes(analyst));
  await close(p);
  await audit.waitFor({state: 'hidden'});
  await button(p, '租户审计').click();
  await audit.getByText(analyst).first().waitFor();
  await audit.getByText('设置模型与预算', {exact:true}).first().waitFor();
  await audit.getByPlaceholder('操作人账号').fill('admin');
  await audit.getByPlaceholder('知识库 ID').fill(a.libraryId);
  const filtered = p.waitForResponse(r => r.url().includes('/audit?actor=admin') || r.url().includes('filterLibrary='));
  await button(audit, '查询').click();
  assert((await filtered).ok());
  await audit.locator('.el-table__expand-icon').first().click();
  await audit.getByText(new RegExp(a.libraryId)).first().waitFor();
  await button(audit, '查看同次请求').click();
  await audit.getByPlaceholder('请求 ID').evaluate(el => {
    if (el.value.length !== 36) throw new Error('Missing request ID');
  });
  await audit.getByText(analyst).first().waitFor();
  await button(audit, '重置').click();
  await audit.getByText('创建租户', {exact:true}).first().waitFor();
  await close(p);
  await audit.waitFor({state: 'hidden'});
  console.log('Platform and tenant audit, actor/library filter, request drilldown and reset passed');
  await pick(p, 1, '工程部');
  const b = await addLibrary(p, '650');
  await p.goBack();
  await p.locator('.empty').waitFor();
  await p.goBack();
  await see(p, '450', '650');
  await p.goForward();
  await p.goForward();
  await see(p, '650', '450');
  await p.reload();
  await see(p, '650', '450');
  console.log('Management, scoped uploads, originals, history and reload passed');

  const second = await openPage(admin);
  await second.goto(origin + '/knowledge?libraryId=' + a.libraryId);
  await see(second, '450', '650');
  assert.deepEqual(selected(second), a);
  await pick(p, 0, sibling);
  await pick(p, 1, '默认工作空间');
  const c = await addLibrary(p, '880');
  await see(second, '450', '880');
  await second.getByPlaceholder('输入问题，检索文档原文').fill('杭州住宿费');
  await button(second, '检索').click();
  await second.locator('.hit').filter({hasText:'450'}).first().waitFor();
  await menu(second, '问答工作台');
  if (memory) await checkMemories(second);
  await second.getByPlaceholder('输入问题，或继续追问…').fill('杭州出差住宿费上限是多少？');
  await button(second, '发送').click();
  const citation = second.locator('.answer a').first();
  await citation.waitFor({ timeout: 60000 });
  if (memory) await checkSummary(second);
  const target = new URL(await citation.getAttribute('href'), origin);
  for (const key of Object.keys(a)) assert.equal(target.searchParams.get(key), a[key]);
  if (traces) {
    await button(second.locator('.turn'), '运行记录').click();
    await viewTrace(second, second.locator('.record'), '知识检索');
    await close(second);
    await second.locator('.record').waitFor({state:'detached'});
  }
  await citation.click();
  await second.locator('mark').filter({hasText:'450'}).waitFor();
  await see(p, '880', '450');
  console.log('Two tabs, old links, hybrid retrieval, SSE chat and cited original passed');
  if (process.env.GROUNDEDRUN_TEST_CENTER === '1') await checkEvaluationCenter(second,a);

  await p.goto(origin + '/knowledge' + query({...a, workspaceId: b.workspaceId}));
  await p.getByText(/所选范围不存在/).waitFor();
  assert.equal(await p.locator('main.library').count(), 0);
  await p.goto(origin + '/knowledge' + query(a));
  await see(p, '450', '650');
  await hold(p, '/knowledge/search');
  await p.getByPlaceholder('输入问题，检索文档原文').fill('杭州住宿费');
  await button(p, '检索').click();
  await interrupt(p, 1, '工程部');
  await pick(p, 2, '产品手册');
  await see(p, '650', '450');
  await menu(p, '问答工作台');
  await p.getByPlaceholder('输入问题，或继续追问…').fill('杭州出差住宿费上限是多少？');
  await hold(p, '/chat/threads/');
  await button(p, '发送').click();
  await interrupt(p, 0, sibling);
  await pick(p, 1, '默认工作空间');
  await pick(p, 2, '产品手册');
  await p.getByText('向知识库提问').waitFor();
  assert.deepEqual(selected(p), c);
  await menu(p, 'Agent 工作台');
  await checkAgents(p);
  if (process.env.GROUNDEDRUN_TEST_MCP === "1") await checkMcp(p);
  if (process.env.GROUNDEDRUN_TEST_SKILLS === "1") await checkSkills(p,browser,c);
  if (traces) await checkTraces(p);
  await p.locator('#agent-task').fill('列出知识库中最近上传的文档。');
  await hold(p, '/chat/agent/runs/stream');
  await button(p, '开始排查').click();
  await interrupt(p, 0, company);
  await pick(p, 1, '工程部');
  await pick(p, 2, '产品手册');
  await p.locator('#agent-task').waitFor();
  assert.equal(await p.locator('#agent-task').inputValue(), '');
  assert.equal(await p.locator('.results').count(), 0);
  for (const module of ['experience','datasets','jobs','runs','dashboard','feedback']) {
    const response = p.waitForResponse(r => r.url().includes('/chat/') && r.ok());
    await p.goto(origin + '/quality/' + module + query(b));
    await response;
  }
  console.log('Mismatched links, delayed search, chat and Agent cancellation, six quality pages passed');

  const otherTenant = '/tenants/' + c.tenantId;
  await api(p, otherTenant + '/members', 'POST', {username: analyst, role: 'TENANT_MEMBER'});
  await api(p, otherTenant + '/workspaces/' + c.workspaceId + '/members/' + analyst, 'PUT', {role: 'WORKSPACE_MEMBER'});
  await api(p, '/libraries/' + c.libraryId + '/members', 'PUT', {username: analyst, role: 'EDITOR'});
  const memberContext = await browser.newContext();
  const reader = await openPage(memberContext);
  await login(reader, analyst, secret);
  await reader.goto(origin + '/knowledge' + query(a));
  await see(reader, '450', '650');
  assert.equal(await reader.locator('.actions').count(), 0);
  const rolePath = '/tenants/' + a.tenantId + '/members/' + analyst;
  await api(p, rolePath, 'PUT', {role: 'TENANT_ADMIN'});
  await reader.evaluate(() => window.dispatchEvent(new Event('focus')));
  await button(reader, '租户审计').click();
  await reader.locator('.audit .el-table__row').first().waitFor();
  await api(p, rolePath, 'PUT', {role: 'TENANT_MEMBER'});
  await button(reader.locator('.audit'), '查询').click();
  await reader.locator('.audit').waitFor({state:'detached'});
  await button(reader, '租户审计').waitFor({state:'hidden'});
  await see(reader, '450', '650');
  console.log('Open audit drawer cleared on tenant demotion');
  if (traces) {
    await api(p, rolePath, 'PUT', {role: 'TENANT_ADMIN'});
    await reader.evaluate(() => window.dispatchEvent(new Event('focus')));
    await button(reader, '租户成本').click();
    const costs = reader.locator('.tenant-costs');
    await costs.getByText('工作空间用量与告警').waitFor();
    await api(p, rolePath, 'PUT', {role: 'TENANT_MEMBER'});
    await button(costs,'刷新成本').click();
    await costs.waitFor({state:'detached'});
    await button(reader,'租户成本').waitFor({state:'hidden'});
    console.log('Open cost drawer cleared on tenant demotion');
  }
  assert.equal(await button(reader, '模型与用量').count(), 0);
  assert.equal(await button(reader, 'MCP 服务').count(), 0);
  const workspaceRole = '/tenants/' + a.tenantId + '/workspaces/' + a.workspaceId + '/members/' + analyst;
  await api(p, workspaceRole, 'PUT', {role: 'WORKSPACE_ADMIN'});
  await reader.evaluate(() => window.dispatchEvent(new Event('focus')));
  await button(reader, '模型与用量').click();
  const models = reader.locator('.models');
  await models.getByRole('tab', {name:'用量与费用'}).click();
  await models.getByText('连接 · 测试').first().waitFor();
  await api(p, workspaceRole, 'PUT', {role: 'WORKSPACE_MEMBER'});
  await button(models, '刷新用量').click();
  await models.waitFor({state:'detached'});
  await button(reader, '模型与用量').waitFor({state:'hidden'});
  console.log('Usage drawer cleared on workspace demotion');
  assert.equal(await button(reader, '上传新文档').count(), 0);
  await pick(reader, 0, sibling);
  await pick(reader, 1, '默认工作空间');
  await pick(reader, 2, '产品手册');
  await see(reader, '880', '450');
  await button(reader, '上传新文档').waitFor();
  await pick(reader, 0, company);
  await pick(reader, 1, '默认工作空间');
  await pick(reader, 2, '产品手册');
  await see(reader, '450', '880');
  assert.equal(await button(reader, '上传新文档').count(), 0);
  await reader.goto(origin + '/knowledge' + query(c));
  await button(reader, '上传新文档').waitFor();
  await api(p, '/libraries/' + c.libraryId + '/members', 'PUT', {username: analyst, role: 'READER'});
  await reader.evaluate(() => window.dispatchEvent(new Event('focus')));
  await reader.locator('.pickers .el-tag').filter({hasText:'只读'}).waitFor();
  await see(reader, '880', '450');
  assert.equal(await button(reader, '上传新文档').count(), 0);
  console.log('Reader to editor to reader across tenants and in-place demotion passed');
  await reader.goto(origin + '/knowledge?libraryId=' + b.libraryId);
  await reader.getByText(/所选范围不存在/).waitFor();
  await reader.goto(origin + '/knowledge' + query(a));
  await see(reader, '450', '650');
  const space = '/tenants/' + a.tenantId + '/workspaces/' + a.workspaceId;
  await api(p, space + '/members/' + analyst, 'DELETE');
  await reader.bringToFront();
  await reader.evaluate(() => window.dispatchEvent(new Event('focus')));
  await reader.getByText(/所选范围不存在/).waitFor();
  assert.equal(await reader.locator('main.library').count(), 0);
  await p.bringToFront();
  await button(p, '工作空间').click();
  const team = drawer(p).locator('li').filter({hasText:'工程部'});
  await button(team, '改名').click();
  await p.locator('.el-message-box:visible input').fill('实施部');
  await button(p.locator('.el-message-box:visible'), '保存').click();
  await p.locator('.pickers .el-select__selected-item').filter({hasText:'实施部'}).first().waitFor();
  assert.deepEqual(selected(p), b);
  const defaultRow = drawer(p).locator('li').filter({hasText:'默认工作空间'});
  await button(defaultRow, '归档').click();
  await button(p.locator('.el-message-box:visible'), '确认').click();
  await button(defaultRow, '恢复').waitFor();
  await second.getByText(/所选范围不存在/).waitFor();
  assert.equal(await second.locator('mark').count(), 0);
  await button(defaultRow, '恢复').click();
  await button(p.locator('.el-message-box:visible'), '确认').click();
  await button(defaultRow, '归档').waitFor();
  await close(p);
  await second.goto(origin + '/knowledge' + query(a));
  await see(second, '450', '650');
  await reader.goto(origin + '/knowledge' + query(a));
  await reader.getByText(/所选范围不存在/).waitFor();
  await p.bringToFront();
  await p.locator('.account-name').click();
  await p.locator('.el-dropdown-menu__item:visible').first().click();
  await p.locator('.el-message-box:visible .el-button--primary').click();
  for (const tab of [p, second]) {
    await tab.getByPlaceholder('用户名').waitFor();
    assert(!tab.url().includes('libraryId'));
    assert.deepEqual(await tab.evaluate(() => Object.keys(sessionStorage).filter(k => k.startsWith('groundedrun.'))), []);
  }
  assert.deepEqual(errors, []);
  console.log('Reader restrictions, revocation, archive, recovery and cross-tab logout passed');
}

(async () => {
  const browser = await chromium.launch({channel:'chrome', headless:true});
  try {
    await run(browser);
  } catch (error) {
    console.error(error, errors);
    for (const ctx of browser.contexts()) for (const tab of ctx.pages()) {
      console.error(tab.url(), (await tab.locator('body').innerText({timeout:1000}).catch(() => '')).slice(-500));
    }
    process.exitCode = 1;
  } finally {
    await browser.close();
  }
})();
