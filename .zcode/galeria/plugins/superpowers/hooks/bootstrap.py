"""Hook próprio SessionStart para Superpowers; instalar como hooks/bootstrap.py.

Processo: /usr/bin/python3 ${ZCODE_PLUGIN_ROOT}/hooks/bootstrap.py, timeoutMs=5000.
Lê somente stdin JSON e skills/using-superpowers/SKILL.md da raiz do plugin.
Injeta apenas startup/resume. Não lê transcrições, credenciais, ambiente ou rede.
Entrada e saída são bytes UTF-8; erro usa stderr e exit 1, nunca exit 2 bloqueante.
"""
import hashlib
import json
from pathlib import Path
import stat
import sys

SKILL_SHA256 = '30f2ab78e20ddc27ee7158ae8d4a2abe161c360981c7cc3548070913142d3dc3'
MAX_STDIN = 65536
MAX_SKILL = 32768
MAX_STDOUT = 32768
MAX_CONTEXTO = 24000
IDIOMA = '''## Idioma da conversa
Todas as respostas, explicações, perguntas e opções de escolha devem estar em
português do Brasil, inclusive campos de ferramentas de perguntas. Exija a mesma
orientação dos auxiliares. Preserve identificadores de código e comandos quando
a tradução impedir seu funcionamento.

'''


def _sem_links(caminho):
    for p in (caminho, *caminho.parents):
        st = p.lstat()
        if stat.S_ISLNK(st.st_mode) or getattr(st, 'st_file_attributes', 0) & 0x400:
            raise ValueError('Link ou reparse point recusado no bootstrap')


def processar(entrada: bytes, raiz: Path) -> bytes:
    """Valida entrada e retorna uma única saída JSON ou vazio para source desconhecido."""
    if len(entrada) > MAX_STDIN:
        raise ValueError('Entrada excede limite de 64 KiB')
    evento = json.loads(entrada.decode('utf-8'))
    if not isinstance(evento, dict):
        raise ValueError('Evento precisa ser um objeto JSON')
    nomes = [evento[chave] for chave in ('hook_event_name', 'hookEventName') if chave in evento]
    if not nomes or any(nome != 'SessionStart' for nome in nomes):
        raise ValueError('Evento SessionStart ausente ou conflitante')
    source = evento.get('source')
    if not isinstance(source, str) or not source:
        raise ValueError('Source do evento ausente ou inválido')
    if source not in ('startup', 'resume'):
        return b''
    raiz = Path(raiz).absolute()
    if '..' in raiz.parts:
        raise ValueError('Raiz contém segmento pai')
    skill = raiz / 'skills/using-superpowers/SKILL.md'
    _sem_links(skill)
    st = skill.stat()
    if not stat.S_ISREG(st.st_mode) or st.st_size > MAX_SKILL:
        raise ValueError('Skill não regular ou acima do limite de tamanho')
    with skill.open('rb') as f:
        dados = f.read(MAX_SKILL + 1)
    if len(dados) > MAX_SKILL:
        raise ValueError('Skill excede limite de tamanho')
    if hashlib.sha256(dados).hexdigest() != SKILL_SHA256:
        raise ValueError('SHA256 da skill divergente')
    contexto = IDIOMA + dados.decode('utf-8')
    if len(contexto) > MAX_CONTEXTO:
        raise ValueError('Limite de contexto excedido; skill não foi truncada')
    saida = (json.dumps({'hookSpecificOutput': {'hookEventName': 'SessionStart',
                                               'additionalContext': contexto}},
                       ensure_ascii=False, separators=(',', ':')) + '\n').encode('utf-8')
    if len(saida) > MAX_STDOUT:
        raise ValueError('Limite de stdout excedido; skill não foi truncada')
    return saida


def executar(stdin=None, stdout=None, stderr=None, raiz=None) -> int:
    """Streams binários para stdin/stdout, textual para stderr; raiz explícita opcional."""
    stdin = sys.stdin.buffer if stdin is None else stdin
    stdout = sys.stdout.buffer if stdout is None else stdout
    stderr = sys.stderr if stderr is None else stderr
    try:
        # absolute, não resolve: resolver apagaria a evidência de links nos ancestrais.
        raiz = Path(__file__).absolute().parent.parent if raiz is None else Path(raiz)
        saida = processar(stdin.read(MAX_STDIN + 1), raiz)
        if saida:
            stdout.write(saida)
            stdout.flush()
        return 0
    except Exception as erro:
        # Não imprimir dados recebidos nem conteúdo de arquivo no diagnóstico.
        stderr.write('Bootstrap Superpowers falhou: ' + type(erro).__name__ + ': ' + str(erro) + '\n')
        return 1


if __name__ == '__main__':
    sys.exit(executar())
