module gated(input clk, input a, output reg y);
    wire derived = clk & a;
    always @(posedge derived) y <= ~y;
endmodule
