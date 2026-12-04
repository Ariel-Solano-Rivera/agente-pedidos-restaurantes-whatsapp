import { useEffect, useState } from 'react';
import { Icon } from '../../design/Icon';
import { EmptyState, PageHeader, Skeleton } from '../../design/States';
import { api } from '../../shared/api';
import './platform.css';

type Activity = { businessId: string; businessName: string; active: boolean; messages: number; customerMessages: number; agentMessages: number; staffMessages: number; openHandoffs: number };
type Dashboard = { range: string; from: string; summary: { businesses: number; activeBusinesses: number; messages: number; customerMessages: number; agentMessages: number; staffMessages: number; openHandoffs: number }; businesses: Activity[] };
const ranges = [{ id: 'TODAY', label: 'Hoy' }, { id: 'LAST_7_DAYS', label: '7 días' }, { id: 'LAST_30_DAYS', label: '30 días' }];

export function PlatformDashboardPage({ auth }: { auth: string }) {
  const [range, setRange] = useState('LAST_30_DAYS'); const [data, setData] = useState<Dashboard>(); const [error, setError] = useState(''); const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let active = true; setError('');
    api<Dashboard>(`/platform/dashboard?range=${range}`, auth).then(result => { if (active) setData(result); }).catch(caught => { if (active) setError(caught instanceof Error ? caught.message : 'No se pudo cargar el resumen.'); });
    return () => { active = false; };
  }, [auth, range, attempt]);
  const filters = <fieldset className="ds-filter-group" aria-label="Período de actividad">{ranges.map(item => <button type="button" key={item.id} className="ds-chip" aria-pressed={range === item.id} onClick={() => setRange(item.id)}><Icon name="check" size={16} className="ds-chip__check" />{item.label}</button>)}</fieldset>;

  return <section className="platform-page">
    <PageHeader title="Dashboard" subtitle="Actividad agregada de la plataforma. No muestra conversaciones ni datos de clientes." aside={filters} />
    {error && !data ? <EmptyState illustration="error" title="No pudimos cargar el dashboard" description={error} action={<button type="button" className="ds-btn ds-btn--primary" onClick={() => setAttempt(value => value + 1)}><Icon name="refresh" />Reintentar</button>} />
      : !data ? <div className="platform-summary" aria-busy="true">{Array.from({ length: 4 }, (_, index) => <div key={index}><Skeleton width="70%" height={15} /><Skeleton width="45%" height={32} /></div>)}</div>
        : <>
          <p className="platform-note"><Icon name="alert" size={16} />Los mensajes se cuentan desde {new Intl.DateTimeFormat('es-EC', { dateStyle: 'medium', timeZone: 'UTC' }).format(new Date(data.from))} UTC. Los valores son agregados por negocio.</p>
          <section className="platform-summary" aria-label="Resumen de actividad">
            <div><span><Icon name="bag" size={17} />Negocios activos</span><strong className="ds-num">{data.summary.activeBusinesses}<small> de {data.summary.businesses}</small></strong></div>
            <div><span><Icon name="chat" size={17} />Mensajes totales</span><strong className="ds-num">{data.summary.messages}</strong></div>
            <div><span><Icon name="alert" size={17} />Derivaciones abiertas</span><strong className="ds-num">{data.summary.openHandoffs}</strong></div>
            <div><span><Icon name="user" size={17} />Atendidos por IA</span><strong className="ds-num">{data.summary.agentMessages}</strong></div>
          </section>
          <section className="platform-panel" aria-labelledby="platform-activity-title">
            <header><div><h2 id="platform-activity-title">Actividad por negocio</h2><p>Mensajes del período y atención que requiere seguimiento.</p></div></header>
            <div className="ds-table-wrap"><table className="ds-table"><thead><tr><th scope="col">Negocio</th><th scope="col" className="is-num">Mensajes</th><th scope="col" className="is-num">Clientes</th><th scope="col" className="is-num">IA</th><th scope="col" className="is-num">Personal</th><th scope="col" className="is-num">Derivaciones abiertas</th></tr></thead><tbody>
              {data.businesses.map(item => <tr key={item.businessId}><td><b>{item.businessName}</b><span className="platform-status">{item.active ? 'Activo' : 'Inactivo'}</span></td><td className="is-num ds-num">{item.messages}</td><td className="is-num ds-num">{item.customerMessages}</td><td className="is-num ds-num">{item.agentMessages}</td><td className="is-num ds-num">{item.staffMessages}</td><td className="is-num ds-num">{item.openHandoffs}</td></tr>)}
            </tbody></table></div>
          </section>
        </>}
  </section>;
}
