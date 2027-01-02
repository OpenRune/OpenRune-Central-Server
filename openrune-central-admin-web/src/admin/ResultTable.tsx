import type { QueryResultPayload } from "../bridgeClient";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";

function formatCell(v: unknown): string {
  if (v === null || v === undefined) {
    return "";
  }
  if (typeof v === "object") {
    return JSON.stringify(v);
  }
  return String(v);
}

export function ResultTable({ result }: { result: QueryResultPayload | null }) {
  if (!result) {
    return <p className="text-sm text-muted-foreground">No query yet.</p>;
  }
  if (result.fields.length === 0 || result.rows.length === 0) {
    return <p className="text-sm text-muted-foreground">No rows yet.</p>;
  }
  return (
    <div className="overflow-auto rounded-md border border-border">
      <Table>
        <TableHeader>
          <TableRow className="hover:bg-transparent">
            {result.fields.map((f) => (
              <TableHead key={f.name} className="h-8 whitespace-nowrap bg-muted/40 text-xs">
                {f.name}
              </TableHead>
            ))}
          </TableRow>
        </TableHeader>
        <TableBody>
          {result.rows.map((row, i) => (
            <TableRow key={i}>
              {result.fields.map((f) => (
                <TableCell key={f.name} className="max-w-[280px] truncate py-1.5 font-mono text-xs align-top">
                  {formatCell(row[f.name])}
                </TableCell>
              ))}
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </div>
  );
}
