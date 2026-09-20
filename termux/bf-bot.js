// bf-bot.js — protótipo Barber Flow no Termux (Baileys puro)
// Canal de controle do agente (via ADB, em /sdcard):
//   cmd:  /sdcard/bf-bot-cmd.json   {"cmd":"pair","number":"55DDN"} | {"cmd":"stop"} | {"cmd":"ping"}
//   stat: /sdcard/bf-bot-status.json (paridade, pairing code, última atividade)
//   log:  /sdcard/bf-bot-log.txt    (append; gira a cada 200KB)
const fs = require('fs')
const path = require('path')
const makeWASocket = require('@whiskeysockets/baileys').default
const { useMultiFileAuthState, fetchLatestBaileysVersion, DisconnectReason, jidNormalizedUser } = require('@whiskeysockets/baileys')
const qrcode = require('qrcode-terminal')

const HOME = process.env.HOME || '.'
const AUTH = path.join(HOME, 'auth')
const SD = '/sdcard'
const CMD = path.join(SD, 'bf-bot-cmd.json')
const STAT = path.join(SD, 'bf-bot-status.json')
const LOGF = path.join(SD, 'bf-bot-log.txt')

const state = { sessions: {} } // jid -> {step, service, pro, date, time}
const SERVICES = [['Corte', 35], ['Barba', 25], ['Corte + Barba', 55]]
const PROS = ['Bruno', 'Tiago']
const TIMES = ['09:00', '10:00', '14:00', '15:00', '16:00']

// ---- utilidades ----
const log = (m) => { try { let s = fs.readFileSync(LOGF, 'utf8'); if (s.length > 200000) s = ''; fs.writeFileSync(LOGF, s + `[${new Date().toISOString()}] ${m}\n`) } catch (_) { try { fs.writeFileSync(LOGF, `[${new Date().toISOString()}] ${m}\n`) } catch (_) {} } }
const stat = (o) => { try { fs.writeFileSync(STAT, JSON.stringify({ ts: new Date().toISOString(), ...o }, null, 1)) } catch (e) { log('stat err ' + e) } }
const sleep = (ms) => new Promise(r => setTimeout(r, ms))

// ---- renderizador de moldura 24 col (port JS do MessageFrame.kt) ----
const W = 24
const stripWide = (s) => s.replace(/[\u2600-\u27BF\u2B00-\u2BFF]/g, '').replace(/[\uFE0F\uFE0E\u200D\u200B]/g, '')
const pad = (s, w) => { s = s.slice(0, w); return s + ' '.repeat(Math.max(0, w - s.length)) }
function frame(body, title) {
  const L = '│ ', R = '│', inner = W - 2 - 1
  const t = stripWide(title || '').trim()
  const lines = []
  if (t) {
    const meio = `─ ${t} `
    lines.push('┌' + meio + '─'.repeat(Math.max(0, W - 1 - meio.length - 1)) + '┐')
  } else lines.push('┌' + '─'.repeat(W - 2) + '┐')
  for (const raw of stripWide(body).split('\n')) {
    let rest = raw
    while (rest.length > inner) {
      let cut = rest.lastIndexOf(' ', inner); if (cut < inner / 3) cut = inner
      lines.push(L + pad(rest.slice(0, cut).trimEnd(), inner) + R)
      rest = rest.slice(cut).trimStart()
    }
    if (/^-{2,}$/.test(rest)) lines.push('├' + '─'.repeat(W - 2) + '┤')
    else if (rest.trim() === '') lines.push('│' + ' '.repeat(inner + 1) + '│')
    else lines.push(L + pad(rest, inner) + R)
  }
  lines.push('└' + '─'.repeat(W - 2) + '┘')
  return '```\n' + lines.join('\n') + '\n```'
}

// ---- fluxo do protótipo ----
function handleMessage(text, jid) {
  const t = (text || '').trim().toLowerCase()
  const s = state.sessions[jid] || { step: 'menu' }
  const save = () => { state.sessions[jid] = s }
  if (t === 'menu' || t === 'oi' || t === 'ola' || t === 'início' || t === 'inicio') { s.step = 'menu'; save(); return { type: 'menu' } }
  if (s.step === 'menu' && t === '1') { s.step = 'service'; save(); return { type: 'poll' } }
  if (s.step === 'service' && /^[1-3]$/.test(t)) { s.service = SERVICES[+t - 1][0]; s.step = 'pro'; save(); return { type: 'text', body: `Serviço: ${s.service}\n───\nCom qual profissional?\n───\n1. ${PROS[0]}\n2. ${PROS[1]}\n0. Qualquer um\n───\nResponda com o número` } }
  if (s.step === 'pro' && /^[0-2]$/.test(t)) { s.pro = t === '0' ? 'Qualquer um' : PROS[+t - 1]; s.step = 'time'; save(); return { type: 'text', body: `Profissional: ${s.pro}\n───\nEscolha o horário:\n───\n${TIMES.map((h, i) => `${i + 1}. ${h}`).join('\n')}\n───\nResponda com o número` } }
  if (s.step === 'time' && /^[1-5]$/.test(t)) { s.time = TIMES[+t - 1]; s.step = 'done'; save(); return { type: 'text', body: `RESERVADO!\n───\nServiço: ${s.service}\nProf.: ${s.pro}\nHoje às ${s.time}\n───\nProtótipo Barber Flow\nvia Baileys no Termux` } }
  return { type: 'menu' }
}
const menuText = () => `Oi! Bot protótipo\nBarber Flow no Termux\n───\n1. Agendar horário\n2. Saber mais\n0. Falar com atendente\n───\nResponda com o número`

// ---- socket Baileys ----
let sock = null
let stop = false

async function start() {
  const { state: auth, saveCreds } = await useMultiFileAuthState(AUTH)
  const { version } = await fetchLatestBaileysVersion()
  sock = makeWASocket({ version, auth: auth, printQRInTerminal: false })
  sock.ev.on('creds.update', saveCreds)
  sock.ev.on('connection.update', async (u) => {
    const { connection, lastDisconnect, qr } = u
    if (qr) { qrcode.generate(qr, { small: true }, (code) => stat({ qr: code })); log('QR gerado (fallback); prefira pair code') }
    if (connection === 'open') { stat({ connected: true, me: jidNormalizedUser(sock.user.id) }); log('CONECTADO como ' + sock.user.id) }
    if (connection === 'close') {
      const code = lastDisconnect?.error?.output?.statusCode
      log('conexão fechada code=' + code)
      stat({ connected: false, lastCode: code })
      if (code !== DisconnectReason.loggedOut && !stop) { await sleep(3000); start() }
    }
  })
  sock.ev.on('messages.upsert', async ({ messages, type }) => {
    if (type !== 'notify') return
    for (const m of messages) {
      if (m.key.fromMe || m.key.remoteJid === 'status@broadcast' || (m.key.remoteJid || '').endsWith('@g.us')) continue
      const text = m.message?.conversation || m.message?.extendedTextMessage?.text || ''
      if (!text) continue
      const jid = m.key.remoteJid
      log('MSG de ' + jid + ': ' + text)
      const reply = handleMessage(text, jid)
      try {
        if (reply.type === 'poll') {
          await sock.sendMessage(jid, { poll: { name: 'Qual serviço?', values: SERVICES.map(s => `${s[0]} — R$ ${s[1]}`), selectableCount: 1 } })
        } else {
          const body = reply.type === 'menu' ? menuText() : reply.body
          await sock.sendMessage(jid, { text: frame(body, 'Barber Flow') })
        }
        log('respondido para ' + jid)
      } catch (e) { log('erro ao responder: ' + e) }
    }
  })
}

// ---- canal de comando (poll /sdcard) ----
let lastCmd = ''
async function cmdLoop() {
  while (!stop) {
    try {
      if (fs.existsSync(CMD)) {
        const raw = fs.readFileSync(CMD, 'utf8')
        if (raw !== lastCmd) {
          lastCmd = raw
          const c = JSON.parse(raw)
          log('CMD: ' + raw)
          if (c.cmd === 'pair' && c.number && sock) {
            const code = await sock.requestPairingCode(c.number.replace(/\D/g, ''))
            stat({ pairingCode: code, pairingFor: c.number })
            log('PAIRING CODE para ' + c.number + ': ' + code)
          } else if (c.cmd === 'stop') { stop = true; stat({ stopped: true }); try { sock.end(undefined) } catch (_) {} process.exit(0) }
          else if (c.cmd === 'ping') stat({ pong: true, connected: !!sock?.user })
        }
      }
    } catch (e) { /* cmd inválido: ignora */ }
    await sleep(2000)
  }
}

stat({ started: true, connected: false })
log('bf-bot iniciado')
start()
cmdLoop()
