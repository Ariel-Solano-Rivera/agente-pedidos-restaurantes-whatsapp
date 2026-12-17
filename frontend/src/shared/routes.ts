import type { View } from '../components/AppShell';

const paths: Record<View, string> = {
  inicio: '/inicio',
  dashboard: '/dashboard',
  pedidos: '/pedidos',
  cocina: '/cocina',
  operacion: '/operacion',
  crm: '/crm',
  derivaciones: '/derivaciones',
  pagos: '/pagos',
  notificaciones: '/notificaciones',
  menu: '/menu',
  catalogo: '/catalogo',
  configuracion: '/configuracion',
  usuarios: '/usuarios',
  'pruebas-rag': '/pruebas-rag',
  negocios: '/plataforma/negocios',
  'plataforma-dashboard': '/plataforma/dashboard',
  'plataforma-pagos': '/plataforma/pagos',
};

export const pathForView = (view: View): string => paths[view];

export function viewFromPath(pathname: string): View | null {
  const normalized = pathname.replace(/\/+$/, '') || '/';
  return (Object.entries(paths).find(([, path]) => path === normalized)?.[0] as View | undefined) ?? null;
}
