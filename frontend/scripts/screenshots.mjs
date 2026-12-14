// Retakes the README screenshots from a running local stack (docker compose up), into docs/screenshots.
//
//   $env:CAREPLAN_ASSISTANT_PASSWORD = '...'; $env:CAREPLAN_PHARMACIST_PASSWORD = '...'
//   npm run screenshots
//
// It creates one synthetic order, with two care plan versions, and approves the second. The passwords come from the
// environment and are only typed into the Keycloak form; every picture is taken with that form empty, and no token is
// ever shown or stored. Because it types passwords and writes data, it refuses any address that is not this computer.
// Browser: Microsoft Edge by default; PLAYWRIGHT_CHANNEL=chrome or chromium for another one.
import { chromium } from '@playwright/test'
import { fileURLToPath } from 'node:url'

const base = process.env.CAREPLAN_BASE_URL || 'http://localhost:3000'
if (!/^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(base)) {
  throw new Error('CAREPLAN_BASE_URL must be a local address such as http://localhost:3000')
}

function required(name) {
  const value = process.env[name]
  if (!value) throw new Error(`Set the environment variable ${name}`)
  return value
}
const passwords = {
  assistant: required('CAREPLAN_ASSISTANT_PASSWORD'),
  pharmacist: required('CAREPLAN_PHARMACIST_PASSWORD'),
}

const folder = fileURLToPath(new URL('../../docs/screenshots/', import.meta.url))
const shot = async (page, name, fullPage = false) => {
  await page.screenshot({ path: `${folder}${name}.png`, fullPage })
  console.log(`saved ${name}.png`)
}

const browser = await chromium.launch({ channel: process.env.PLAYWRIGHT_CHANNEL || 'msedge' })

/** A fresh browser context signed in as the given account; also returns the request headers of that session. */
async function signIn(username, beforeFilling) {
  const context = await browser.newContext({ baseURL: base, viewport: { width: 1280, height: 800 } })
  const page = await context.newPage()
  await page.goto('/orders')
  const button = page.getByRole('button', { name: 'Sign in', exact: true })
  await button.waitFor()
  if (beforeFilling) await shot(page, 'auth-sign-in')
  await button.click()
  await page.locator('#username').waitFor()
  if (beforeFilling) await shot(page, 'auth-keycloak-login')
  await page.locator('#username').fill(username)
  await page.locator('#password').fill(passwords[username])
  const apiCall = page.waitForRequest(
    (request) => request.url().includes('/api/v1/orders') && !!request.headers().authorization)
  await page.locator('#kc-login').click()
  const headers = { Authorization: (await apiCall).headers().authorization }
  await page.getByRole('heading', { name: 'Orders', exact: true }).waitFor()
  return { context, page, headers }
}

async function expectStatus(response, status, what) {
  if (response.status() !== status) throw new Error(`${what}: HTTP ${response.status()}`)
  return response
}

try {
  const assistant = await signIn('assistant', true)

  // Synthetic data only. The numbers change on every run, so that no run is refused as a duplicate of the last.
  const unique = String(Date.now()).slice(-5)
  const created = await expectStatus(await assistant.context.request.post('/api/v1/orders', {
    headers: assistant.headers,
    data: {
      patientFirstName: 'Demo', patientLastName: 'Patient', patientMrn: `7${unique}`,
      patientAllergies: 'Penicillin',
      providerName: `Dr. Demo ${unique}`, providerNpi: `55500${unique}`,
      medicationName: 'IVIG', primaryDiagnosis: 'G70.00',
      additionalDiagnoses: ['I10'], medicationHistory: ['Pyridostigmine 60 mg as needed'],
      patientRecords: 'Synthetic clinical note used for screenshots.',
    },
  }), 201, 'create order')
  const { id } = await created.json()
  for (let attempt = 0; ; attempt++) {
    const answer = await assistant.context.request.get(`/api/v1/orders/${id}/status`, { headers: assistant.headers })
    if ((await answer.json()).status.toLowerCase() === 'completed') break
    if (attempt > 60) throw new Error('the care plan did not complete within a minute')
    await assistant.page.waitForTimeout(1000)
  }

  await assistant.page.goto(`/orders/${id}`)
  await assistant.page.getByRole('button', { name: 'Download', exact: true }).waitFor()
  await shot(assistant.page, 'auth-assistant')
  await assistant.context.close()

  const pharmacist = await signIn('pharmacist')
  const { page } = pharmacist
  await shot(page, 'orders-list')

  await page.goto('/')
  await page.getByRole('button', { name: 'Create Order', exact: true }).waitFor()
  await shot(page, 'new-order-form', true)

  // A second version, so that there is something to compare.
  await expectStatus(await pharmacist.context.request.post(`/api/v1/orders/${id}/careplan/upload`, {
    headers: pharmacist.headers,
    multipart: {
      content: [
        'Problem list', '- Need for therapy optimization', '- Risk of infusion reactions', '',
        'Goals', '- Improve symptom control within 2 weeks', '',
        'Pharmacist interventions', '- Verify dose and schedule', '- Premedicate before the infusion', '',
        'Monitoring plan', '- Vital signs every 15 minutes during the infusion',
      ].join('\n'),
    },
  }), 200, 'upload a version')

  await page.goto(`/orders/${id}`)
  await page.getByRole('button', { name: 'Regenerate', exact: true }).waitFor()
  await shot(page, 'auth-pharmacist')
  await shot(page, 'order-detail', true)

  await page.goto(`/orders/${id}/versions`)
  const approve = page.getByRole('button', { name: 'Approve this version' })
  await approve.waitFor()
  const seen = page.getByRole('checkbox', { name: 'I have seen the check results above.' })
  if (await seen.count()) await seen.check()
  await approve.click()
  await page.getByText(/^Approved by you on /).waitFor()
  await shot(page, 'versions-approved', true)
  await page.getByRole('tab', { name: 'Compare' }).click()
  await page.getByRole('tabpanel').waitFor()
  await page.waitForTimeout(500)
  await shot(page, 'versions-compare', true)

  await page.goto('/dashboard')
  await page.getByRole('group', { name: 'Total orders' }).waitFor()
  await page.waitForTimeout(1000) // the charts draw themselves
  await shot(page, 'dashboard', true)
  await pharmacist.context.close()
} finally {
  await browser.close()
}
