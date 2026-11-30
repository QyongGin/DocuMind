const parsedTopK = Number.parseInt(import.meta.env.VITE_DEFAULT_TOP_K ?? '8', 10)
const parsedTablePreviewRows = Number.parseInt(import.meta.env.VITE_TABLE_PREVIEW_ROWS ?? '10', 10)

export const env = {
  apiBaseUrl: import.meta.env.VITE_API_BASE_URL ?? '/api',
  defaultTopK: Number.isInteger(parsedTopK) && parsedTopK > 0 ? parsedTopK : 8,
  tablePreviewRows: Number.isInteger(parsedTablePreviewRows) && parsedTablePreviewRows > 0 ? parsedTablePreviewRows : 10,
}
