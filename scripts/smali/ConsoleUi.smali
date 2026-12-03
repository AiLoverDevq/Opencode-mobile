# Glue only: all rendering/layout/theme comes from compiled APK components.
.class public final Ldev/openport/harness/console/ConsoleUi;
.super Ljava/lang/Object;

.method public static text(Ljava/lang/String;LG/p;)V
    .locals 22
    move-object/from16 v0, p0
    const/4 v1, 0x0
    const-wide/16 v2, 0x0
    const-wide/16 v4, 0x0
    const/4 v6, 0x0
    const/4 v7, 0x0
    const-wide/16 v8, 0x0
    const/4 v10, 0x0
    const-wide/16 v11, 0x0
    const/4 v13, 0x0
    const/4 v14, 0x0
    const/4 v15, 0x0
    const/16 v16, 0x0
    const/16 v17, 0x0
    move-object/from16 v18, p1
    const/16 v19, 0x6
    const/16 v20, 0x0
    const v21, 0x1fffe
    invoke-static/range {v0 .. v21}, LD/Y1;->b(Ljava/lang/String;LS/p;JJLC0/l;LC0/n;JLI0/i;JIZIILx0/H;LG/p;III)V
    return-void
.end method

.method public static render(LG/p;)V
    .locals 23
    move-object/from16 v22, p0
    const v0, 0x4c434f4e
    move-object/from16 v1, v22
    invoke-virtual {v1, v0}, LG/p;->Q(I)V

    const-string v0, "original-linux-console"
    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->onEnter()LA1/c;
    move-result-object v1
    move-object/from16 v2, v22
    invoke-static {v0, v1, v2}, LG/d;->c(Ljava/lang/Object;LA1/c;LG/p;)V

    const-string v0, "Console Android"
    move-object/from16 v1, v22
    invoke-static {v0, v1}, Ldev/openport/harness/console/ConsoleUi;->text(Ljava/lang/String;LG/p;)V

    # The APK's own generic text lambda supplies the original field label.
    const v0, 0x4c434f4f
    new-instance v1, Lm1/Z;
    const-string v2, "Comando (Android sh)"
    const/4 v3, 0x4
    invoke-direct {v1, v2, v3}, Lm1/Z;-><init>(Ljava/lang/String;I)V
    move-object/from16 v2, v22
    invoke-static {v0, v1, v2}, LO/f;->b(ILn1/c;LG/p;)LO/a;
    move-result-object v21

    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->input()Ljava/lang/String;
    move-result-object v0
    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->onInput()LA1/c;
    move-result-object v1
    sget-object v2, LS/m;->a:LS/m;
    const/high16 v3, 0x3f800000
    invoke-static {v2, v3}, Landroidx/compose/foundation/layout/c;->c(LS/p;F)LS/p;
    move-result-object v2
    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->busy()Z
    move-result v3
    xor-int/lit8 v3, v3, 0x1
    const/4 v4, 0x0
    move-object/from16 v5, v21
    const/4 v6, 0x0
    const/4 v7, 0x0
    const/4 v8, 0x0
    const/4 v9, 0x0
    const/4 v10, 0x0
    const/4 v11, 0x0
    const/4 v12, 0x1
    const/4 v13, 0x0
    const/4 v14, 0x0
    const/4 v15, 0x0
    const/16 v16, 0x0
    move-object/from16 v17, v22
    const/16 v18, 0x0
    const/16 v19, 0x0
    # R8 removed the default-modifier branch: pass a real original modifier.
    # Same mask as original Linux input, only nullable placeholder defaulted.
    const v20, 0x7dffb0
    invoke-static/range {v0 .. v20}, LD/S0;->a(Ljava/lang/String;LA1/c;LS/p;ZLx0/H;LO/a;LO/a;LO/a;LO/a;LD0/M;Lx/P;Lx/O;ZIILZ/M;LD/U1;LG/p;III)V

    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->onRun()LA1/a;
    move-result-object v0
    const/4 v1, 0x0
    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->busy()Z
    move-result v2
    xor-int/lit8 v2, v2, 0x1
    const/4 v3, 0x0
    const/4 v4, 0x0
    const/4 v5, 0x0
    const/4 v6, 0x0
    const/4 v7, 0x0
    new-instance v8, Ldev/openport/harness/console/ConsoleLabel;
    const-string v9, "Executar comando"
    invoke-direct {v8, v9}, Ldev/openport/harness/console/ConsoleLabel;-><init>(Ljava/lang/String;)V
    move-object/from16 v9, v22
    const/4 v10, 0x0
    const/16 v11, 0x1fa
    invoke-static/range {v0 .. v11}, LD/e1;->b(LA1/a;LS/p;ZLZ/M;LD/r;LD/w;Ln/x;Lr/Z;LA1/f;LG/p;II)V

    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->onCancel()LA1/a;
    move-result-object v0
    const/4 v1, 0x0
    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->busy()Z
    move-result v2
    const/4 v3, 0x0
    const/4 v4, 0x0
    const/4 v5, 0x0
    new-instance v6, Ldev/openport/harness/console/ConsoleLabel;
    const-string v7, "Cancelar comando"
    invoke-direct {v6, v7}, Ldev/openport/harness/console/ConsoleLabel;-><init>(Ljava/lang/String;)V
    move-object/from16 v7, v22
    const/4 v8, 0x0
    const/16 v9, 0x1fa
    invoke-static/range {v0 .. v9}, LD/e1;->i(LA1/a;LS/m;ZLZ/M;LD/r;Lr/Z;LA1/f;LG/p;II)V

    const-string v0, "bash"
    invoke-static {}, Ldev/openport/harness/console/LinuxConsoleAdapter;->output()Ljava/lang/String;
    move-result-object v1
    const/4 v2, 0x1
    move-object/from16 v3, v22
    const/4 v4, 0x0
    invoke-static {v0, v1, v2, v3, v4}, Lm1/f2;->g(Ljava/lang/String;Ljava/lang/String;ZLG/p;I)V
    const/4 v0, 0x0
    invoke-virtual {v3, v0}, LG/p;->p(Z)V
    return-void
.end method
